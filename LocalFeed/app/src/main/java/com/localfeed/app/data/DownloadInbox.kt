package com.localfeed.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

enum class InboxStatus { WAITING, RUNNING, DONE, FAILED, PARTIAL }
data class InboxEvent(val key: String, val name: String, val uri: String, val status: InboxStatus, val detail: String, val retryAfterMs: Long? = null)

data class InboxArchive(
    val rootUri: String, val documentUri: String, val sourceUri: String,
    val sourceDeleted: Boolean, val name: String, val attempt: Int = 0,
    val removedSourceIds: Set<Long> = emptySet()
)

data class InboxRule(val id: String, val source: String, val target: String, val enabled: Boolean = true)

/** Emitted only after a verified directory listing, including an empty source folder. */
data class InboxSourceSnapshot(val ruleId: String, val directoryKey: String, val presentKeys: Set<String>,
                               val ignoredKeys: Set<String> = emptySet())

fun inboxDocumentKey(uri: Uri): String = runCatching {
    uri.authority + "|" + DocumentsContract.getDocumentId(uri)
}.getOrDefault(uri.toString())

/** Single-worker inbox. Source deletion only follows a verified, durable copy. */
class DownloadInbox(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    private val prefs = context.getSharedPreferences("localfeed_inboxes", Context.MODE_PRIVATE)
    private val photoExtensions=setOf("jpg","jpeg","png","webp","bmp","avif","heic")
    private fun photoName(name: String)=name.substringAfterLast('.',"").lowercase() in photoExtensions
    fun rulesOrNull(): List<InboxRule>? = runCatching {
        val a = JSONArray(prefs.getString("rules","[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { InboxRule(it.getString("id"),it.getString("source"),it.getString("target"),it.optBoolean("enabled",true)) }
    }.getOrNull()
    fun rules(): List<InboxRule> = rulesOrNull().orEmpty()
    private fun store(rules: List<InboxRule>) {
        val a=JSONArray(); rules.forEach { a.put(JSONObject().put("id",it.id).put("source",it.source).put("target",it.target).put("enabled",it.enabled)) }
        check(prefs.edit().putString("rules",a.toString()).commit()) { "收件箱配置保存失败" }
    }
    fun add(source: Uri, target: Uri) {
        require(source != target) { "来源和归档目录不能相同" }
        val sourceId=android.provider.DocumentsContract.getTreeDocumentId(source)
        val targetId=android.provider.DocumentsContract.getTreeDocumentId(target)
        fun overlaps(a: String,b: String)=a==b || a.startsWith(if(b.endsWith(':')) b else "$b/") || b.startsWith(if(a.endsWith(':')) a else "$a/")
        require(source.authority != target.authority || !overlaps(sourceId,targetId)) { "来源和归档目录不能互相包含" }
        require(rules().none { old ->
            val s=Uri.parse(old.source); val t=Uri.parse(old.target)
            (s.authority==source.authority && overlaps(android.provider.DocumentsContract.getTreeDocumentId(s),sourceId)) ||
            (t.authority==source.authority && overlaps(android.provider.DocumentsContract.getTreeDocumentId(t),sourceId)) ||
            (s.authority==target.authority && overlaps(android.provider.DocumentsContract.getTreeDocumentId(s),targetId))
        }) { "目录已用于其他收件箱，请勿交叉转移" }
        store(rules()+InboxRule(UUID.randomUUID().toString(),source.toString(),target.toString()))
    }
    fun toggle(id: String) = store(rules().map { if(it.id==id) it.copy(enabled=!it.enabled) else it })
    fun remove(id: String) = store(rules().filterNot { it.id==id })

    private class Trace(val rule: InboxRule, val name: String, val uri: String,
        val sourceLabel: String, val targetLabel: String, val emit: (InboxEvent) -> Unit) {
        var stage="检查目录授权"
        var archiveReady=false
        var sourceDeleted=false
        var archiveUri=""
        val steps=mutableListOf<String>()
        fun step(value: String) { stage=value; steps+=value; report(InboxStatus.RUNNING,"正在"+value) }
        fun report(status: InboxStatus, reason: String, retryAfterMs: Long? = null) {
            val detail="阶段："+stage+"\n结果："+reason+"\n来源："+sourceLabel+"\n文件："+name+"\n归档："+targetLabel+"\n来源状态："+(if(sourceDeleted) "已删除" else "未删除（保留来源）")+
                "\n副本状态："+(if(archiveReady) "已校验归档" else "尚未完成归档校验")+
                (if(archiveUri.isBlank()) "" else "\n副本位置："+archiveUri)+"\n\n本次步骤：\n"+steps.joinToString("\n")
            emit(InboxEvent(rule.id+"|"+uri,name,uri,status,detail,retryAfterMs))
        }
        fun failure(e: Exception) {
            val causes=generateSequence<Throwable>(e) { it.cause }.take(6).joinToString("\n") {
                it.javaClass.simpleName+": "+(it.message?.takeIf { m -> m.isNotBlank() } ?: "该异常未提供文字说明")
            }
            report(if(archiveReady && !sourceDeleted) InboxStatus.PARTIAL else InboxStatus.FAILED,causes)
        }
    }
    fun scan(
        onEvent: (InboxEvent)->Unit,
        onProgress: (String)->Unit = {},
        withFileLock: (() -> Unit) -> Unit = { it() },
        onArchived: (InboxArchive) -> Unit = {},
        onSourceDeleted: (String) -> Set<Long> = { emptySet() },
        onSourceSnapshot: (InboxSourceSnapshot) -> Unit = {}
    ) {
        // SharedPreferences.all copies the map; read once rather than once per media file.
        val transfers = prefs.all.keys.filter { it.startsWith("transfer:") }.associateByTo(linkedMapOf()) {
            documentKey(Uri.parse(it.removePrefix("transfer:").substringAfter('|')))
        }
        rules().filter { it.enabled }.forEach { rule ->
            var directory=Trace(rule,"下载收件箱",rule.source,rule.source,rule.target,onEvent)
            try {
                directory.stage="检查目录授权"
                val source=DocumentFile.fromTreeUri(context,Uri.parse(rule.source)) ?: error("来源目录不可用")
                val target=DocumentFile.fromTreeUri(context,Uri.parse(rule.target)) ?: error("归档目录不可用")
                directory=Trace(rule,"下载收件箱",rule.source,source.name ?: rule.source,target.name ?: rule.target,onEvent)
                check(source.canRead()) { "来源目录不可读，请重新授权来源目录" }
                check(target.canRead() && target.canWrite()) { "归档目录不可读写，请重新授权归档目录" }
                directory.stage="读取来源目录"
                val files=listChecked(source)
                // A failed/partial listing never issues a snapshot. A legitimate empty listing
                // can close history for missing sources without touching the transfer journal.
                val snapshot=InboxSourceSnapshot(rule.id,inboxDocumentKey(source.uri),
                    files.mapTo(linkedSetOf()) { inboxDocumentKey(it.uri) })
                fun stillConfigured()=rules().any { it.id==rule.id && it.enabled && it.source==rule.source && it.target==rule.target }
                if(stillConfigured()) onSourceSnapshot(snapshot)
                if(files.isEmpty()) return@forEach
                val ignoredKeys=linkedSetOf<String>()
                var checkedMarker=false
                var count=0
                // Ready photos first: a large video must not unnecessarily delay a batch of images.
                val ordered=files.map { it to (it.name ?: "文件") }.sortedBy { if(photoName(it.second)) 0 else 1 }
                for ((file,name) in ordered) {
                    // Changes take effect at file boundaries; never abandon an in-flight copy.
                    if (rules().none { it.id == rule.id && it.enabled && it.target == rule.target }) break
                    val trace=Trace(rule,name,file.uri.toString(),directory.sourceLabel,directory.targetLabel,onEvent)
                    var removedIds = emptySet<Long>()
                    try {
                        trace.stage="读取文件属性"
                        if(eligible(file)) {
                            count++; onProgress("收件箱检查 · "+trace.name)
                            // Observation needs no shared write lock, and starts while a library scan runs.
                            if(stableSignature(file,trace)!=null) withFileLock {
                                try {
                                    // Re-read after acquiring the lock: a downloader could have written
                                    // while another task held it. Never transfer a newly changed file.
                                    val signature=stableSignature(file,trace)
                                    if(signature!=null) {
                                        // Do not enumerate a large archive directory while files are merely waiting.
                                        if(!checkedMarker) {
                                            checkedMarker=true
                                            runCatching { if(".nomedia" !in checkedNames(target).values) target.createFile("application/octet-stream",".nomedia") }
                                        }
                                        transferStable(file,target,trace,transfers,signature)
                                    }
                                } catch(e: Exception) { trace.failure(e) }
                                // Remove the exact source rows immediately while holding the file lock.
                                if (trace.sourceDeleted) {
                                    try { removedIds = onSourceDeleted(trace.uri) }
                                    catch(e: Exception) { trace.failure(e) }
                                }
                            }
                        } else {
                            // A present but no longer eligible source (e.g. a zero-byte file)
                            // is not an active waiting task. Only existing UI history is closed.
                            ignoredKeys+=inboxDocumentKey(file.uri)
                        }
                    } catch(e: Exception) { trace.failure(e) }
                    // Publication is outside the lock and happens for every verified archive,
                    // including a partial success whose source could not be deleted.
                    if (trace.archiveReady && trace.archiveUri.isNotBlank()) onArchived(
                        InboxArchive(rule.target,trace.archiveUri,trace.uri,trace.sourceDeleted,trace.name,
                            removedSourceIds=removedIds)
                    )
                }
                if(ignoredKeys.isNotEmpty() && stillConfigured())
                    onSourceSnapshot(snapshot.copy(ignoredKeys=ignoredKeys))
                if(count>0) {
                    directory.stage="目录检查完成"
                    directory.report(InboxStatus.DONE,"已检查 "+count+" 个候选文件；逐项状态见文件任务")
                }
            } catch(e: Exception) { directory.failure(e) }
        }
    }
    private fun eligible(f: DocumentFile): Boolean {
        val name=f.name?.lowercase() ?: return false
        if(!f.isFile || name.startsWith('.') || f.length()<=0) return false
        if(listOf(".part",".tmp",".download",".crdownload").any { name.endsWith(it) }) return false
        return f.type?.let { it.startsWith("image/") || it.startsWith("video/") } == true ||
            name.substringAfterLast('.',"") in setOf("jpg","jpeg","png","webp","gif","bmp","avif","heic","mp4","mkv","mov","webm","m4v","avi","3gp")
    }
    private fun digest(uri: Uri): String {
        val hash=MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer=ByteArray(256*1024)
            while(true) { val n=input.read(buffer); if(n<0) break; hash.update(buffer,0,n) }
        } ?: error("文件无法读取")
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun documentKey(uri: Uri): String = inboxDocumentKey(uri)

    private fun sameDocument(a: Uri,b: Uri): Boolean {
        if(a==b) return true
        if(a.authority!=b.authority) return false
        return runCatching { DocumentsContract.getDocumentId(a)==DocumentsContract.getDocumentId(b) }.getOrDefault(false)
    }
    private fun sameTree(a: String,b: String): Boolean {
        val x=Uri.parse(a); val y=Uri.parse(b)
        return x.authority==y.authority && DocumentsContract.getTreeDocumentId(x)==DocumentsContract.getTreeDocumentId(y)
    }
    // DocumentFile.listFiles can turn provider exceptions into an empty/partial list.
    // Verify an explicit query before treating a recorded copy as missing.
    private fun listChecked(parent: DocumentFile): Array<DocumentFile> {
        check(parent.canRead()) { "目录不可读，请重新授权；保留来源与转移记录" }
        val query=DocumentsContract.buildChildDocumentsUriUsingTree(parent.uri,DocumentsContract.getDocumentId(parent.uri))
        val ids=mutableSetOf<String>()
        context.contentResolver.query(query,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),null,null,null)?.use { cursor ->
            while(cursor.moveToNext()) ids+=cursor.getString(0)
        } ?: error("文件提供器未返回目录列表，请稍后重试或重新授权")
        val files=parent.listFiles()
        check(files.map { DocumentsContract.getDocumentId(it.uri) }.toSet()==ids) { "目录读取不完整或仍在变化，下次扫描重试；保留来源" }
        return files
    }
    // Read names in one cursor rather than invoking DocumentFile.name for every sibling.
    // Retain the independent ID-list verification used by recovery/collision checks.
    private fun checkedNames(parent: DocumentFile): Map<String,String> {
        check(parent.canRead()) { "目录不可读，请重新授权；保留来源" }
        val query=DocumentsContract.buildChildDocumentsUriUsingTree(parent.uri,DocumentsContract.getDocumentId(parent.uri))
        val names=linkedMapOf<String,String>()
        context.contentResolver.query(query,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use { cursor ->
            while(cursor.moveToNext()) {
                check(!cursor.isNull(1)) { "目录文件名不完整；保留来源" }
                names[cursor.getString(0)]=cursor.getString(1)
            }
        } ?: error("文件提供器未返回目录列表；保留来源")
        check(parent.listFiles().map { DocumentsContract.getDocumentId(it.uri) }.toSet()==names.keys) {
            "目录读取不完整或正在变化；保留来源，下次重试"
        }
        return names
    }
    private fun copyIn(parent: DocumentFile,state: JSONObject): DocumentFile? {
        val files=listChecked(parent)
        files.firstOrNull { sameDocument(it.uri,Uri.parse(state.getString("uri"))) }?.let { return it }
        val finalName=state.optString("finalName")
        return if(finalName.isBlank()) null else files.firstOrNull { it.name==finalName }
    }
    private fun ownedTemp(file: DocumentFile)=file.name?.let { it.startsWith(".localfeed-") && it.endsWith(".part") }==true

    private fun stableSignature(file: DocumentFile,trace: Trace): String? {
        trace.stage="检测文件是否稳定"
        val key=file.uri.toString()
        val signature=file.length().toString()+":"+file.lastModified()
        val observed="observed:"+key; val seen="seen:"+key; val now=clock()
        // Only recognized still-image types get the shorter window. Videos and unknown files keep 30s.
        val window=if(photoName(trace.name) &&
            file.type?.startsWith("image/")==true) 5_000L else 30_000L
        val firstSeen=prefs.getLong(seen,now)
        // Clock rollback must not leave a file stuck in the waiting state.
        if(prefs.getString(observed,null)!=signature || firstSeen>now || prefs.getLong(seen,-1L)<0) {
            // Observation is not a transfer journal. Losing it on process death only restarts the wait.
            prefs.edit().putString(observed,signature).putLong(seen,now).apply()
            trace.report(InboxStatus.WAITING,"文件首次发现或仍在变化；约 ${window/1000} 秒后前台自动复查",window); return null
        }
        val remaining=window-(now-firstSeen)
        if(remaining>0) {
            trace.report(InboxStatus.WAITING,"等待文件稳定；约 ${(remaining+999)/1000} 秒后前台自动复查",remaining); return null
        }
        return signature
    }

    private fun transferStable(file: DocumentFile,target: DocumentFile,trace: Trace,transfers: MutableMap<String,String>,signature: String) {
        val key=file.uri.toString()
        trace.step("恢复转移记录")
        val journalKey=transfers.getOrPut(documentKey(file.uri)) { "transfer:"+trace.rule.id+"|"+key }
        var journal=prefs.getString(journalKey,null)?.let { JSONObject(it) }
        if(journal!=null) {
            trace.archiveUri=journal.optString("uri")
            check(journal.optString("signature")==signature) { "来源文件已变化，保留来源与已有副本，请手动检查" }
        }
        val name=file.name ?: error("缺少文件名")
        var sourceHash = ""
        // Existing verified hashes retain their strict source-change protection.
        // Fresh copies calculate SHA-256 during the copy, eliminating one full source read.
        if (journal?.optString("hash")?.isNotBlank() == true) {
            trace.step("读取来源并计算校验值")
            sourceHash=digest(file.uri)
            check(journal.optString("hash")==sourceHash) { "来源内容已变化，停止转移并保留来源" }
        }
        var created: DocumentFile? = null
        if(journal==null) {
            trace.step("创建临时副本")
            val temp=target.createFile("application/octet-stream",".localfeed-"+UUID.randomUUID()+".part") ?: error("无法创建归档文件，检查空间与目录授权")
            created=temp
            journal=JSONObject().put("signature",signature).put("uri",temp.uri.toString()).put("hash",sourceHash).put("ready",false)
                .put("target",trace.rule.target)
            trace.archiveUri=temp.uri.toString()
            if(!prefs.edit().putString(journalKey,journal.toString()).commit()) { temp.delete(); error("转移记录保存失败") }
        }
        val state=requireNotNull(journal)
        trace.step("恢复归档副本")
        // Legacy records have no target: their saved URI retains the old tree grant.
        val oldTarget=state.optString("target",state.getString("uri"))
        val changed=!sameTree(oldTarget,trace.rule.target)
        val oldParent=if(changed) DocumentFile.fromTreeUri(context,Uri.parse(oldTarget))
            ?: error("旧归档目录不可用，请重新授权旧目录；保留来源") else target
        var candidate=created ?: copyIn(oldParent,state)
        if(candidate!=null && !ownedTemp(candidate)) {
            if (sourceHash.isBlank()) {
                sourceHash=digest(file.uri)
                state.put("hash",sourceHash)
            }
            check(candidate.length()==file.length() && digest(candidate.uri)==sourceHash) { "恢复副本校验失败，保留来源与副本" }
            state.put("uri",candidate.uri.toString()).put("ready",true)
        }
        if(changed) {
            trace.step("迁移旧归档记录")
            check(state.optString("previousUri").isBlank()) { "上一次目录迁移尚未完成；请先选回上一次归档目录完成恢复，再更换目录" }
            check(!state.optBoolean("ready")) { "旧目录已有正式归档文件；请将归档目录重新选回旧目录完成转移，或手动整理；保留来源，不创建重复文件" }
            check(candidate==null || ownedTemp(candidate)) { "旧副本不是本应用临时文件，保留来源与副本" }
        }
        if(changed || candidate==null) {
            check(!state.optBoolean("ready")) { "已归档文件不在目录列表中，可能已被移动或删除；保留来源，请检查旧副本" }
            trace.step(if(changed) "在当前归档目录恢复转移" else "重建已确认缺失的临时副本")
            // Keep the previous temporary copy until the replacement passes full verification.
            if(candidate!=null) state.put("previousUri",candidate.uri.toString()).put("previousTarget",oldTarget)
            val temp=target.createFile("application/octet-stream",".localfeed-"+UUID.randomUUID()+".part")
                ?: error("无法创建归档临时文件，检查空间与授权；保留来源")
            state.put("uri",temp.uri.toString()).put("target",trace.rule.target).put("ready",false).put("finalName","")
            if(!prefs.edit().putString(journalKey,state.toString()).commit()) { temp.delete(); error("恢复记录保存失败；保留来源") }
            candidate=temp
        }
        val archive=requireNotNull(candidate)
        state.put("uri",archive.uri.toString()).put("target",trace.rule.target)
        check(prefs.edit().putString(journalKey,state.toString()).commit()) { "恢复记录保存失败；保留来源" }
        trace.archiveUri=archive.uri.toString()
        if(!state.optBoolean("ready")) {
            // Reuse and verify an existing complete temporary copy rather than copying again.
            trace.step("检查已有临时副本")
            val complete=sourceHash.isNotBlank() && archive.length()==file.length() && digest(archive.uri)==sourceHash
            if(!complete) {
                trace.step("复制文件内容")
                val hash=MessageDigest.getInstance("SHA-256")
                context.contentResolver.openInputStream(file.uri)?.use { input ->
                    context.contentResolver.openOutputStream(archive.uri,"wt")?.use { output ->
                        val buffer=ByteArray(256*1024)
                        while(true) {
                            val n=input.read(buffer)
                            if(n<0) break
                            output.write(buffer,0,n); hash.update(buffer,0,n)
                        }
                    } ?: error("归档文件不可写")
                } ?: error("来源文件不可读")
                val copiedHash=hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                check(sourceHash.isBlank() || sourceHash==copiedHash) { "来源内容已变化，停止转移并保留来源" }
                sourceHash=copiedHash
                state.put("hash",sourceHash)
                check(prefs.edit().putString(journalKey,state.toString()).commit()) { "复制校验记录保存失败；保留来源" }
            }
            trace.step("校验临时副本")
            check(archive.length()==file.length() && digest(archive.uri)==sourceHash) { "归档长度或校验值不符，保留来源" }
            val siblings=checkedNames(target)
            var finalName=state.optString("finalName")
            if(finalName.isBlank()) {
                finalName=if(name !in siblings.values) name else {
                    val dot=name.lastIndexOf('.')
                    if(dot>0) name.substring(0,dot)+"-"+UUID.randomUUID().toString().take(8)+name.substring(dot)
                    else name+"-"+UUID.randomUUID().toString().take(8)
                }
                state.put("finalName",finalName)
                check(prefs.edit().putString(journalKey,state.toString()).commit()) { "重命名意图保存失败" }
            }
            trace.step("重命名归档副本")
            val namesakes=siblings.filterValues { it==finalName }.keys
            check(namesakes.all { it==DocumentsContract.getDocumentId(archive.uri) }) { "归档文件名已被其他文件占用；保留来源和副本，不覆盖" }
            if(archive.name!=finalName) check(archive.renameTo(finalName)) { "文件提供器拒绝重命名；保留来源与已复制副本" }
            state.put("uri",archive.uri.toString()).put("ready",true)
            check(prefs.edit().putString(journalKey,state.toString()).commit()) { "归档状态保存失败" }
        }
        trace.archiveUri=archive.uri.toString()
        trace.step("复核来源与归档副本")
        check(file.length().toString()+":"+file.lastModified()==signature && digest(file.uri)==sourceHash) { "来源文件仍在写入，暂不删除" }
        check(archive.length()==file.length() && digest(archive.uri)==sourceHash) { "归档复核失败，暂不删除" }
        trace.archiveReady=true
        val previous=state.optString("previousUri")
        if(previous.isNotBlank()) {
            trace.step("清理已替换的旧临时副本")
            val parent=DocumentFile.fromTreeUri(context,Uri.parse(state.getString("previousTarget")))
                ?: error("新副本已校验，但旧临时目录不可用；请重新授权旧目录后重试")
            val old=listChecked(parent).firstOrNull { sameDocument(it.uri,Uri.parse(previous)) }
            if(old!=null) {
                check(ownedTemp(old) && !sameDocument(old.uri,archive.uri)) { "旧副本状态改变，停止清理；保留来源" }
                check(old.delete()) { "新副本已校验，但旧临时副本清理失败；保留来源，下次重试" }
            }
            state.put("previousUri","").put("previousTarget","")
            check(prefs.edit().putString(journalKey,state.toString()).commit()) { "旧副本清理记录保存失败；保留来源" }
        }
        trace.step("删除来源文件")
        check(file.delete()) { "已归档，但来源删除失败；下次扫描只重试删除，不重复复制" }
        trace.sourceDeleted=true
        trace.step("保存完成记录")
        check(prefs.edit().remove(journalKey).remove("observed:"+key).remove("seen:"+key).commit()) { "文件已转移，但完成记录保存失败" }
        trace.stage="转移完成"
        trace.report(InboxStatus.DONE,"已校验并完成转移")
    }
}
