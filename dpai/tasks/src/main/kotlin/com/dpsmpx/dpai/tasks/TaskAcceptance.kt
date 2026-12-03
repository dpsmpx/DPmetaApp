package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.core.state.TaskState

/** Итог всей цепочки (ТЗ автоматизации, §10), отдельно от состояния планировщика. */
enum class AcceptanceVerdict { PASS, FAIL, BLOCKED, NEEDS_REVIEW, INCOMPLETE }

data class TaskAcceptance(
    val verdict: AcceptanceVerdict,
    val verification: VerificationRecord?,
    val pendingReviews: List<ReviewRole>,
)

/** Итог восстанавливается из тех же фактов, по которым оркестратор допускает завершение. */
fun TaskRecord.acceptance(): TaskAcceptance {
    val pending = reviewsLeft()
    val verdict = when {
        state == TaskState.BLOCKED -> AcceptanceVerdict.BLOCKED
        state == TaskState.FAILED || verification?.verdict == "FAILED" ||
            reviews.values.any { it.verdict == ReviewVerdict.BLOCKED } -> AcceptanceVerdict.FAIL
        verification?.verdict != "PASSED" || verification.reportHash.isNullOrBlank() -> AcceptanceVerdict.INCOMPLETE
        pending.isNotEmpty() && state in setOf(TaskState.VERIFIED, TaskState.DONE) -> AcceptanceVerdict.NEEDS_REVIEW
        state != TaskState.DONE || reviews.values.any { it.verdict == ReviewVerdict.WAIVED } -> AcceptanceVerdict.INCOMPLETE
        else -> AcceptanceVerdict.PASS
    }
    return TaskAcceptance(verdict, verification, pending)
}
