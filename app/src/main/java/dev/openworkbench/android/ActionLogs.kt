package dev.openworkbench.android

import dev.openworkbench.core.github.*
import kotlinx.coroutines.*

fun WorkbenchController.showActionJobs(run: GithubWorkflowRun) {
    val repo = state.value.detail.repository ?: return
    val epoch = securityEpoch
    val initial = WorkbenchDialog.ActionJobs(repo, run)
    showDialog(initial)
    launch("action-jobs") {
        try {
            val jobs = withContext(Dispatchers.IO) { githubClient().jobs(repo.owner.login, repo.name, run.id, PageRequest(1, 100)).items }
            val current = state.value.dialog as? WorkbenchDialog.ActionJobs
            if (epoch == securityEpoch && current === initial) showDialog(initial.copy(jobs = jobs, loading = false))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { val current = state.value.dialog as? WorkbenchDialog.ActionJobs; if (epoch == securityEpoch && current === initial) showDialog(initial.copy(loading = false, error = WorkbenchController.friendly(error))) }
    }
}
fun WorkbenchController.showJobLog(repo: GithubRepository, job: GithubJob) {
    val epoch = securityEpoch
    val initial = WorkbenchDialog.ActionLog(repo, job.id, job.name)
    showDialog(initial)
    launch("action-log") {
        try {
            val value = withContext(Dispatchers.IO) { githubClient().jobLogs(repo.owner.login, repo.name, job.id).value }
            val current = state.value.dialog as? WorkbenchDialog.ActionLog
            if (epoch == securityEpoch && current === initial) showDialog(initial.copy(text = value.text, truncated = value.truncated, loading = false))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { val current = state.value.dialog as? WorkbenchDialog.ActionLog; if (epoch == securityEpoch && current === initial) showDialog(initial.copy(loading = false, error = WorkbenchController.friendly(error))) }
    }
}
