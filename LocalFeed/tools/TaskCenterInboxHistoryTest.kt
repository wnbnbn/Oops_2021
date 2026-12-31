import android.content.Context
import android.net.Uri
import com.localfeed.app.core.InboxHistory
import com.localfeed.app.data.*
import com.localfeed.app.ui.*

fun main() {
    val context=Context()
    val center=TaskCenter(context)
    val dir="content://files/tree/Inbox"
    val missing=dir+"/document/missing"
    val present=dir+"/document/present"
    val other="content://files/tree/Other/document/present"
    val orphan=dir+"/document/orphan"
    val empty=dir+"/document/empty"
    val paused=dir+"/document/paused"
    fun event(rule:String,uri:String)=InboxEvent("$rule|$uri",uri.substringAfterLast('/'),uri,
        InboxStatus.WAITING,"阶段：检测文件是否稳定")
    fun state(rule:String,uri:String)=center.snapshot().single { it.id==InboxHistory.taskId("$rule|$uri") }.state
    val deletion=center.startPersistent("删除任务","保留","",TaskOperation.PERMANENT_DELETE,listOf(123L))
    center.reportInbox(event("a",missing))
    center.reportInbox(event("a",present))
    center.reportInbox(event("a",empty))
    center.reportInbox(event("b",other))
    center.reportInbox(event("old",orphan))
    center.reportInbox(event("paused",paused))
    center.reconcileInboxSource(InboxSourceSnapshot("a",inboxDocumentKey(Uri.parse(dir)),
        setOf(inboxDocumentKey(Uri.parse(present)),inboxDocumentKey(Uri.parse(empty))),
        setOf(inboxDocumentKey(Uri.parse(empty)))))
    check(state("a",missing)==TaskState.CANCELLED)
    check(state("a",present)==TaskState.QUEUED)
    check(state("a",empty)==TaskState.CANCELLED)
    check(state("b",other)==TaskState.QUEUED)
    center.reconcileInboxRules(mapOf("a" to true,"b" to true,"paused" to false))
    check(state("old",orphan)==TaskState.CANCELLED)
    check(state("paused",paused)==TaskState.CANCELLED)
    check(center.resumable().single().id==deletion)
    val restored=TaskCenter(context)
    check(restored.snapshot().count { it.state==TaskState.CANCELLED }==4)
    restored.clearFinished()
    check(restored.snapshot().size==3 && restored.resumable().single().id==deletion)
    check(TaskCenter(context).snapshot().none { it.state==TaskState.CANCELLED })
    center.reportInbox(event("a",missing))
    check(state("a",missing)==TaskState.QUEUED) // A real new file can reappear.
    check(context.nodes.isEmpty())
    println("Inbox task history reconciliation, restart, clear and deletion isolation: PASS")
}
