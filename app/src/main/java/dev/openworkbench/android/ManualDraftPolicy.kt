package dev.openworkbench.android

import dev.openworkbench.core.runtime.RuntimeValidation

/** Early editor feedback; core publication validation remains authoritative. */
object ManualDraftPolicy {
    fun validate(before: String, after: String, title: String) {
        require(RuntimeValidation.utf8Bytes(before) <= 30 * 1024 && RuntimeValidation.utf8Bytes(after) <= 30 * 1024) { "编辑器仅支持每份30KiB以内的完整UTF-8文本，请缩小改动。" }
        require('\u0000' !in before && '\u0000' !in after) { "不支持含NUL的文本。" }
        require(title.isNotBlank() && title.length <= 256 && RuntimeValidation.utf8Bytes(title) <= 1024 && '\u0000' !in title) { "请填写256字符以内的提交标题。" }
    }
}
