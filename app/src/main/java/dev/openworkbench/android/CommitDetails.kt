package dev.openworkbench.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.openworkbench.core.github.GithubChangedFile
import dev.openworkbench.core.github.GithubCommit
import java.util.Locale

/** Opens one read-only commit detail request and ignores stale results. */
fun WorkbenchController.showCommitDetails(repo: dev.openworkbench.core.github.GithubRepository, sha: String) {
    require(sha.matches(Regex("[0-9a-fA-F]{40}"))) { "Expected full Git SHA" }
    val canonicalSha = sha.lowercase(Locale.ROOT)
    val epoch = securityEpoch
    val initial = WorkbenchDialog.CommitDetail(repo, canonicalSha)
    showDialog(initial)
    launch("commit-detail-${repo.id}-$canonicalSha") {
        try {
            val response = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                githubClient().commit(repo.owner.login, repo.name, canonicalSha)
            }
            if (!response.value.sha.equals(canonicalSha, ignoreCase = true)) {
                throw UserFacingException("GitHub 返回的提交 SHA 与请求不一致；未显示该提交详情。")
            }
            if (epoch == securityEpoch && state.value.dialog === initial) {
                showDialog(initial.copy(value = response.value, loading = false))
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (epoch == securityEpoch && state.value.dialog === initial) {
                showDialog(initial.copy(loading = false, error = WorkbenchController.friendly(error)))
            }
        }
    }
}

/**
 * Read-only commit details. The host owns loading, error conversion, and dismissal; this content
 * only renders the exact response snapshot and never infers missing GitHub fields.
 */
@Composable
fun CommitDetailContent(dialog: WorkbenchDialog.CommitDetail) {
    var patchToView by remember(dialog) { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth().heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(dialog.repo.fullName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("提交 SHA：${dialog.sha}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        if (dialog.loading) CircularProgressIndicator()
        dialog.error?.takeIf { it.isNotBlank() }?.let { error ->
            Surface(color = MaterialTheme.colorScheme.errorContainer) {
                Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        dialog.value?.let { commit ->
            CommitSummary(commit)
            Spacer(Modifier.height(UiDesign.medium))
            CommitFiles(commit.files) { patchToView = it }
        }
    }

    patchToView?.let { patch ->
        RuntimeArtifactViewer(
            title = "提交补丁 · ${dialog.sha.take(12)}",
            text = patch,
            onDismiss = { patchToView = null },
        )
    }
}

@Composable
private fun CommitSummary(commit: GithubCommit) {
    val author = commit.commit.author
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(commit.commit.message.ifBlank { "（提交消息未提供）" }, style = MaterialTheme.typography.bodyLarge)
        Text("作者：${author?.name?.takeIf { it.isNotBlank() } ?: "（未提供）"}", style = MaterialTheme.typography.bodyMedium)
        author?.email?.takeIf { it.isNotBlank() }?.let { Text("邮箱：$it", style = MaterialTheme.typography.bodySmall) }
        Text("日期：${author?.date?.takeIf { it.isNotBlank() } ?: "（未提供）"}", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CommitFiles(files: List<GithubChangedFile>, onViewPatch: (String) -> Unit) {
    if (files.isEmpty()) {
        Text(
            "首响应未提供文件列表；不能据此证明提交没有文件。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    Text("变更文件（首响应 ${files.size} 个）", style = MaterialTheme.typography.titleSmall)
    Text(
        "以下为 GitHub 首响应返回的文件；此读取未跟进分页，因此不保证这是完整提交文件列表。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 390.dp),
        verticalArrangement = Arrangement.spacedBy(UiDesign.cardGap),
    ) {
        itemsIndexed(files, key = { index, file -> "$index:${file.filename}" }) { _, file ->
            ChangedFileCard(file, onViewPatch)
        }
    }
}

@Composable
private fun ChangedFileCard(file: GithubChangedFile, onViewPatch: (String) -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = UiDesign.shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(file.filename, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(file.status, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Text("+${file.additions} / -${file.deletions}", style = MaterialTheme.typography.bodySmall)
                Text(" · ${file.changes} 处变更", style = MaterialTheme.typography.bodySmall)
            }
            val patch = file.patch
            if (patch == null) {
                Text(
                    "补丁未提供（GitHub 返回 null；不伪造补丁）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                UiSecondaryButton(
                    onClick = { onViewPatch(patch) },
                    modifier = Modifier.align(Alignment.End),
                ) { Text("查看完整补丁") }
            }
        }
    }
}
