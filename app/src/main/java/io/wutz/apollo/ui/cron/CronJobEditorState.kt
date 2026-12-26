package io.wutz.apollo.ui.cron

import io.wutz.apollo.data.model.CreateCronJobRequest
import io.wutz.apollo.data.model.CronBlueprint
import io.wutz.apollo.data.model.CronJob
import io.wutz.apollo.data.model.DeliveryTarget
import io.wutz.apollo.data.model.UpdateCronJobRequest
import io.wutz.apollo.data.ws.toJsonElement
import io.wutz.apollo.ui.common.UiText
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Form values and pure editor rules; loading, saving and rollback belong to [CronJobsViewModel]. */
data class CronJobEditorState(
    val isOpen: Boolean = false,
    val isNew: Boolean = false,
    val jobId: String? = null,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val toastMessage: UiText? = null,
    // Form fields
    val name: String = "",
    val schedule: String = "",
    /** [schedule] as loaded from an existing job; an update sends the schedule only when it differs. */
    val loadedSchedule: String? = null,
    val prompt: String = "",
    val deliver: String = "local",
    val skills: String = "",
    val model: String = "",
    val provider: String = "",
    val base_url: String = "",
    val script: String = "",
    val workdir: String = "",
    val enabled: Boolean = true,
    val no_agent: Boolean = false,
    // Run continuity: when true, the job's own previous output is injected
    // into each subsequent run via context_from=["self"] (backend cron
    // self-continuity). Only meaningful for recurring jobs.
    val runContinuity: Boolean = false,
    // Loaded sources, "self" and other jobs. The editor only offers "self", but every save must keep the others.
    val contextFrom: List<String> = emptyList(),
    // Monitor mode: one of monitor_script / monitor_url set at a time
    // (mutually exclusive on the backend; incompatible with no_agent).
    val monitorMode: String = "off", // "off" | "script" | "url"
    val monitor_script: String = "",
    val monitor_url: String = "",
    // Blueprint start-from state (new jobs only)
    val blueprints: List<CronBlueprint> = emptyList(),
    val deliveryTargets: List<DeliveryTarget> = emptyList(),
    val selectedBlueprintKey: String? = null,
    val blueprintValues: Map<String, String> = emptyMap(),
) {
    val selectedBlueprint: CronBlueprint?
        get() = blueprints.firstOrNull { it.key == selectedBlueprintKey }

    /** Delivery ids offered by the picker: origin, then local + connected platforms. */
    val deliveryOptions: List<String>
        get() =
            buildList {
                add("origin")
                addAll(deliveryTargets.map { it.id })
                if (deliveryTargets.none { it.id == "local" }) {
                    add("local")
                }
            }

    /** Whether the user changed a form value compared to [initial]; dialog status and picker data do not count. */
    internal fun hasChangesFrom(initial: CronJobEditorState): Boolean = formValues() != initial.formValues()

    private fun formValues(): CronJobEditorState =
        copy(
            isOpen = false,
            isNew = false,
            jobId = null,
            isLoading = false,
            isSaving = false,
            toastMessage = null,
            blueprints = emptyList(),
            deliveryTargets = emptyList(),
        )

    /** Pick a start-from blueprint (null = blank job); seeds its slot defaults. */
    internal fun selectBlueprint(key: String?): CronJobEditorState {
        val blueprint = key?.let { k -> blueprints.firstOrNull { it.key == k } }
        return copy(
            selectedBlueprintKey = key,
            blueprintValues = blueprint?.fields?.associate { it.name to it.defaultText }.orEmpty(),
            toastMessage = null,
        )
    }

    internal fun applyFieldChange(
        name: String,
        value: String,
    ): CronJobEditorState =
        when (name) {
            "name" -> copy(name = value)

            "schedule" -> copy(schedule = value)

            "prompt" -> copy(prompt = value)

            "deliver" -> copy(deliver = value)

            "skills" -> copy(skills = value)

            "model" -> copy(model = value)

            "provider" -> copy(provider = value)

            "base_url" -> copy(base_url = value)

            "script" -> copy(script = value)

            "workdir" -> copy(workdir = value)

            "run_continuity" -> copy(runContinuity = value.toBooleanStrictOrNull() ?: false)

            // Monitor fields are mutually exclusive: entering one clears the other.
            "monitor_script" -> copy(monitor_script = value, monitor_url = if (value.isNotBlank()) "" else monitor_url)

            "monitor_url" -> copy(monitor_url = value, monitor_script = if (value.isNotBlank()) "" else monitor_script)

            else -> this
        }

    internal fun toggleNoAgent(): CronJobEditorState =
        copy(
            no_agent = !no_agent,
            // Monitor mode is incompatible with no_agent on the backend
            // (cron/jobs.py _validate_job_mode_invariants). Clear it when
            // turning no_agent ON so stale monitor values cannot reject a save.
            monitorMode = if (!no_agent) "off" else monitorMode,
            monitor_script = if (!no_agent) "" else monitor_script,
            monitor_url = if (!no_agent) "" else monitor_url,
        )

    /** Selecting a monitor source clears the other one; selecting "off" clears both. */
    internal fun setMonitorMode(mode: String): CronJobEditorState =
        copy(
            monitorMode = mode,
            monitor_script = if (mode != "script") "" else monitor_script,
            monitor_url = if (mode != "url") "" else monitor_url,
        )

    private fun contextSources(): List<String> =
        when {
            !runContinuity -> contextFrom - "self"
            "self" in contextFrom -> contextFrom
            else -> contextFrom + "self"
        }

    internal fun toCreateRequest(): CreateCronJobRequest =
        CreateCronJobRequest(
            name = name,
            schedule = schedule,
            prompt = prompt,
            deliver = deliver,
            skills = skills.lines().map { it.trim() }.filter { it.isNotEmpty() },
            model = model.ifBlank { null },
            provider = provider.ifBlank { null },
            base_url = base_url.ifBlank { null },
            script = script.ifBlank { null },
            workdir = workdir.ifBlank { null },
            no_agent = no_agent,
            context_from = contextSources().ifEmpty { null },
            monitor_script = monitor_script.ifBlank { null },
            monitor_url = monitor_url.ifBlank { null },
        )

    /** Updates share create's normalization, but explicitly send nulls to clear stored values. */
    internal fun toUpdateRequest(): UpdateCronJobRequest {
        val fields = toCreateRequest()
        val updates =
            buildMap<String, Any?> {
                if (fields.name.isNotEmpty()) put("name", fields.name)
                // Re-sending an untouched schedule can fail (a display text is not parseable, a one-time job may
                // be in the past) and makes the server recompute the next run.
                if (fields.schedule != loadedSchedule) put("schedule", fields.schedule)
                put("prompt", fields.prompt)
                put("deliver", fields.deliver)
                put("skills", fields.skills)
                put("model", fields.model)
                put("provider", fields.provider)
                put("base_url", fields.base_url)
                put("script", fields.script)
                put("workdir", fields.workdir)
                put("no_agent", fields.no_agent)
                put("context_from", fields.context_from)
                put("monitor_script", fields.monitor_script)
                put("monitor_url", fields.monitor_url)
            }
        return UpdateCronJobRequest(updates = updates.mapValues { it.value.toJsonElement() })
    }

    /** Only the follow-up monitor update trims its configured sources. */
    internal fun toMonitorUpdateRequest(): UpdateCronJobRequest =
        UpdateCronJobRequest(
            updates =
                buildMap {
                    if (monitor_script.isNotBlank()) {
                        put("monitor_script", JsonPrimitive(monitor_script.trim()))
                    }
                    if (monitor_url.isNotBlank()) {
                        put("monitor_url", JsonPrimitive(monitor_url.trim()))
                    }
                },
        )

    companion object {
        internal fun fromJob(
            job: CronJob,
            requestedJobId: String,
            deliveryTargets: List<DeliveryTarget>,
        ): CronJobEditorState {
            val schedule = extractScheduleString(job)
            return CronJobEditorState(
                isOpen = true,
                isNew = false,
                jobId = requestedJobId,
                deliveryTargets = deliveryTargets,
                name = job.name,
                schedule = schedule,
                loadedSchedule = schedule,
                prompt = job.prompt.orEmpty(),
                deliver = job.deliver ?: "local",
                skills = (job.skills ?: emptyList()).joinToString("\n"),
                model = job.model.orEmpty(),
                provider = job.provider.orEmpty(),
                base_url = job.base_url.orEmpty(),
                script = job.script.orEmpty(),
                workdir = job.workdir.orEmpty(),
                enabled = job.enabled ?: true,
                no_agent = job.no_agent ?: false,
                runContinuity = job.context_from?.contains("self") ?: false,
                contextFrom = job.context_from.orEmpty(),
                monitorMode =
                    when {
                        !job.monitor_script.isNullOrBlank() -> "script"
                        !job.monitor_url.isNullOrBlank() -> "url"
                        else -> "off"
                    },
                monitor_script = job.monitor_script.orEmpty(),
                monitor_url = job.monitor_url.orEmpty(),
            )
        }

        private fun extractScheduleString(job: CronJob): String {
            val s = job.schedule
            return when (s) {
                is JsonPrimitive -> {
                    s.content
                }

                // The server sends `expr` (cron) or `run_at` (once), both accepted as input again; an interval's
                // display text ("every 30m") is accepted too.
                is JsonObject -> {
                    listOf("value", "expr", "run_at").firstNotNullOfOrNull { (s[it] as? JsonPrimitive)?.contentOrNull }
                        ?: job.scheduleText
                }

                else -> {
                    job.scheduleText
                }
            }
        }
    }
}
