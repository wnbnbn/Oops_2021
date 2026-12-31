package com.localfeed.app.core

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/** Process-wide: separate activities/repositories must not mutate SAF files concurrently. */
object InboxWork {
    val storageLock = ReentrantLock(true)
    private val active = AtomicBoolean(false)
    fun begin(): Boolean = active.compareAndSet(false, true)
    fun end() { active.set(false) }
}

/** Coalesce arrivals by document, publish bounded batches rather than a snapshot per file. */
class InboxBatchQueue<T> {
    private val pending = LinkedHashMap<String, T>()
    @Synchronized fun offer(key: String, value: T) { pending[key] = value }
    @Synchronized fun drain(limit: Int): List<T> {
        require(limit > 0)
        val out = ArrayList<T>(minOf(limit, pending.size))
        val iterator = pending.entries.iterator()
        while (iterator.hasNext() && out.size < limit) {
            out += iterator.next().value
            iterator.remove()
        }
        return out
    }
    @Synchronized fun isEmpty(): Boolean = pending.isEmpty()
}

/** Plan a bounded follow-up from each observation, not from the end of a long batch. */
class InboxRetryPlan(private val clock: () -> Long = { System.nanoTime()/1_000_000L }) {
    private var earliest: Long? = null
    private var failed=false
    fun waiting(delayMs: Long) {
        val at=clock()+delayMs.coerceAtLeast(0L)
        earliest=minOf(earliest ?: at,at)
    }
    fun failure() { failed=true }
    fun nextDelay(): Long {
        val idle=if(failed && earliest==null) 30_000L else 10_000L
        return minOf(idle,earliest?.let { it-clock() } ?: idle).coerceIn(1_000L,30_000L)
    }
}

/** Stable identity shared with legacy task history. Never touches files or transfer journals. */
object InboxHistory {
    fun taskId(eventKey: String): String =
        java.util.UUID.nameUUIDFromBytes(("inbox:"+eventKey).toByteArray(Charsets.UTF_8)).toString()

    fun belongsToRule(recordId: String, uri: String, ruleId: String): Boolean =
        uri.isNotBlank() && recordId==taskId("$ruleId|$uri")

    fun obsoleteRuleReason(taskId: String, uri: String, rules: Map<String,Boolean>): String? {
        val rule=rules.entries.firstOrNull { belongsToRule(taskId,uri,it.key) }
        return when {
            rule==null -> "原收件箱规则已不存在"
            !rule.value -> "收件箱规则已暂停"
            else -> null
        }
    }

    fun missingFromSnapshot(taskId: String, uri: String, ruleId: String,
                            documentKey: String, directoryKey: String, presentKeys: Set<String>): Boolean =
        belongsToRule(taskId,uri,ruleId) && documentKey!=directoryKey && documentKey !in presentKeys
}
