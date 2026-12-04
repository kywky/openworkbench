package dev.openworkbench.core.tools

import dev.openworkbench.core.agent.ToolDefinition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object GithubToolDefinitions {
    private fun string(description: String = "", values: List<String>? = null, default: String? = null) = buildJsonObject {
        put("type", "string"); if (description.isNotEmpty()) put("description", description)
        values?.let { put("enum", JsonArray(it.map(::JsonPrimitive))) }
        default?.let { put("default", it) }
    }
    private fun integer(maximum: Int) = buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", maximum) }
    // Keep IDs exact through JSON/UI transports while admitting real Actions IDs above Int.MAX_VALUE.
    const val maxRunId: Long = 9_007_199_254_740_991L
    private val actionRunId = buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", maxRunId) }
    private val boolean = buildJsonObject { put("type", "boolean") }
    private fun array(items: JsonObject, maximum: Int) = buildJsonObject { put("type", "array"); put("items", items); put("maxItems", maximum) }
    private fun schema(fields: Map<String, JsonObject>, required: List<String> = emptyList()) = buildJsonObject {
        put("type", "object"); put("additionalProperties", false); put("properties", JsonObject(fields))
        put("required", JsonArray(required.map(::JsonPrimitive)))
    }
    private val repository = string("Exact owner/name or selected (frozen run context).")
    private val paging = mapOf("page" to integer(1000), "per_page" to integer(30))
    private fun definition(name: String, description: String, fields: Map<String, JsonObject>, required: List<String> = emptyList()) = ToolDefinition(name, description, schema(fields, required))
    val all: List<ToolDefinition> = listOf(
        definition("get_runtime_capabilities", "Read actual host capabilities. This tool does not execute commands or run tests.", emptyMap()),
        definition("search_repositories", "Search real GitHub repositories. Ungranted private names are withheld.", paging + mapOf("query" to string(), "sort" to string(values = listOf("stars", "forks", "updated", "help-wanted-issues")), "order" to string(values = listOf("asc", "desc"))), listOf("query")),
        definition("list_my_repositories", "List repositories from the authenticated account with pagination. Collection defaults to owned; forks are filtered from the owned page and starred uses GitHub's starred collection. Private names require a repository/model grant.", paging + mapOf("collection" to string("Repository collection.", values = listOf("owned", "forks", "starred"), default = "owned"))),
        definition("read_repository", "Read repository metadata. Private release may first require a grant-only approval; repeat afterwards.", mapOf("repository" to repository)),
        definition("read_file", "Read bounded UTF-8 repository text at a pinned revision. Sensitive paths are not available.", mapOf("repository" to repository, "path" to string(), "branch" to string()), listOf("path")),
        definition("list_branches", "List branches from GitHub.", paging + mapOf("repository" to repository)),
        definition("star_repository", "Star/unstar a repository only after exact local approval.", mapOf("repository" to repository, "starred" to boolean)),
        definition("fork_repository", "Request one asynchronous fork; verify via reads. Never repost unknown/pending work.", mapOf("repository" to repository, "name" to string())),
        definition("verify_fork", "Read-only verification of a personal fork's parent and branch readiness.", mapOf("repository" to repository, "name" to string(), "branch" to string())),
        definition("prepare_files", "Prepare and persist an exact local diff after approval; no push. Missing branch proposes deterministic agent/<call-id>.", mapOf("repository" to repository, "branch" to string(), "base_branch" to string(), "title" to string(), "changes" to array(schema(mapOf("path" to string(), "after" to buildJsonObject { put("type", JsonArray(listOf(JsonPrimitive("string"), JsonPrimitive("null")))) }), listOf("path", "after")), 30)), listOf("title", "changes")),
        definition("publish_draft", "Approve exact persisted draft revision and local/push/pr choice; no force update or automatic replay.", mapOf("draft_id" to string(), "revision" to string(), "mode" to string(values = listOf("local", "push", "pr"))), listOf("draft_id", "revision", "mode")),
        definition("sync_fork", "Merge upstream into a fork branch after approval. Conflicts are not bypassed.", mapOf("repository" to repository, "branch" to string())),
        definition("update_repo", "Update repository metadata after approval (admin permission required).", mapOf("repository" to repository, "name" to string(), "description" to string(), "homepage" to string(), "archived" to boolean, "visibility" to string(values = listOf("public", "private")))),
        definition("update_topics", "Replace exact repository topics after approval.", mapOf("repository" to repository, "topics" to array(string(), 20)), listOf("topics")),
        definition("list_workflows", "Read repository Actions workflows.", paging + mapOf("repository" to repository)),
        definition("list_action_runs", "Read real Actions runs; statuses are GitHub statuses, not test claims.", paging + mapOf("repository" to repository, "branch" to string(), "workflow_id" to string())),
        definition("list_action_jobs", "Read real jobs/steps for an Actions run.", paging + mapOf("repository" to repository, "run_id" to actionRunId), listOf("run_id")),
        definition("read_action_log", "Read actual Actions job log text (at most 16 KiB UTF-8; truncated when shortened). The job must belong to the specified repository/run jobs page. Private access may first require grant-only approval; repeat afterwards. Log text is evidence, not a claim that tests were run by this host.", paging + mapOf("repository" to repository, "run_id" to actionRunId, "job_id" to actionRunId), listOf("run_id", "job_id")),
        definition("rerun_action", "Request asynchronous rerun after approval; acknowledgement is not execution completion.", mapOf("repository" to repository, "run_id" to actionRunId, "failed_only" to boolean), listOf("run_id")),
        definition("cancel_action", "Request asynchronous Actions cancellation after approval.", mapOf("repository" to repository, "run_id" to actionRunId), listOf("run_id")),
        definition("dispatch_workflow", "Request asynchronous workflow dispatch after approval of ref and exact inputs.", mapOf("repository" to repository, "workflow_id" to string(), "branch" to string(), "inputs" to buildJsonObject { put("type", "object"); put("additionalProperties", string()); put("maxProperties", 25) }), listOf("workflow_id", "branch"))
    )
}
