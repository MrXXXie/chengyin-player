package dev.localaudio.player.data

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Opt-in queue. Recovery never starts a network request on its own. */
object AutoMatch {
    data class Progress(val running:Boolean=false, val done:Int=0, val total:Int=0,
        val saved:Int=0, val stage:String="待开始",
        val unfinished:Set<Long> = emptySet(),
        val failures:Map<Long,String> = emptyMap(), val review:Map<Long,TrackEnrichment> = emptyMap())
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var worker: Job? = null
    private val state = MutableStateFlow(Progress())
    val progress = state.asStateFlow()
    fun enabled(context: Context) = context.getSharedPreferences("matching",0).getBoolean("enabled",false)
    private var revision = 0L
    private var journal: MatchJournal? = null

    suspend fun restore(context: Context, tracks: List<TrackEntity>) {
        if (tracks.isEmpty() || state.value.running) return
        val token = ++revision
        try {
            EnrichmentStore.awaitReady()
            val db = MatchDatabase.get(context)
            journal = db
            val rows = db.read()
            if (revision != token) return
            val byId = tracks.associateBy { it.id }
            val valid = rows.filter { row ->
                val track = byId[row.id] ?: return@filter false
                row.copy(queued=true, failure=null, candidate=null) == MatchEntry(track, EnrichmentStore.get(row.id))
            }
            state.value = state.value.copy(
                unfinished=valid.filter { it.queued }.mapTo(linkedSetOf()) { it.id },
                failures=valid.mapNotNull { row -> row.failure?.let { row.id to it } }.toMap(),
                review=valid.mapNotNull { row -> row.candidate?.let { row.id to it } }.toMap()
            )
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            if (revision == token) state.value = state.value.copy(stage="无法读取上次匹配进度")
        }
    }

    fun cancel() {
        revision++
        worker?.cancel()
        worker=null
        state.value=state.value.copy(running=false,stage="已取消")
    }
    fun accept(id:Long) {
        revision++
        state.value=state.value.copy(review=state.value.review-id, failures=state.value.failures-id,
            unfinished=state.value.unfinished-id)
        // A newer manual revision also invalidates this row if cleanup is interrupted.
        scope.launch { runCatching { journal?.remove(id) } }
    }
    fun start(context:Context, tracks:List<TrackEntity>, retry:Boolean=false) {
        val app=context.applicationContext
        if (!enabled(app)) return
        cancel()
        val memo=app.getSharedPreferences("match_times",0)
        val now=System.currentTimeMillis()
        val service = OnlineMetadataService(app)
        state.value = state.value.copy(running=true,done=0,saved=0,total=0,stage="检查本地资料")
        worker = scope.launch {
            try {
                EnrichmentStore.awaitReady()
                val batch = withContext(Dispatchers.IO) {
                    tracks.distinctBy { it.id }.filter { t ->
                        ensureActive()
                        if (t.mimeType == "audio/x-dsd-iso") return@filter false
                        if (retry) return@filter true
                        val e = EnrichmentStore.get(t.id)
                        val info = t.resolved(e)
                        val missingArtist = info.artist.isBlank()
                        val missingAlbum = info.album.isBlank()
                        val broken = !e?.coverFile.isNullOrBlank() && !validCoverFile(e.coverFile)
                        val missingCover = !t.hasEmbeddedArt && (e?.coverFile.isNullOrBlank() || broken)
                        val missingLyrics = e?.hasLyrics != true && t.localLyrics.isBlank()
                        val missing = missingArtist || missingAlbum || missingCover || missingLyrics
                        missing && (broken || now - memo.getLong(t.id.toString(), 0) > 86400000)
                    }
                }
                if (batch.isEmpty()) {
                    state.value = state.value.copy(running = false, done = 0, total = 0, saved = 0,
                        stage = "没有需要查询的新项目，近期已查项可单独重试")
                    return@launch
                }
                state.value = state.value.copy(total=batch.size, stage="准备查询 ${batch.size} 首")
                val db = MatchDatabase.get(app)
                journal = db
                val entries = batch.associate { t ->
                    t.id to MatchEntry(t, EnrichmentStore.get(t.id)).copy(candidate=state.value.review[t.id])
                }
                db.put(entries.values.toList())
                state.value=state.value.copy(unfinished=state.value.unfinished+entries.keys)
                var queried = false
                for (t in batch) {
                    ensureActive()
                    if (!enabled(app)) break
                    val existing = EnrichmentStore.get(t.id)
                    val entry = entries.getValue(t.id)
                    if (entry.revision != (existing?.updatedAt ?: 0L)) {
                        db.remove(t.id)
                        state.value=state.value.copy(done=state.value.done+1,unfinished=state.value.unfinished-t.id)
                        continue
                    }
                    val current = t.resolved(existing)
                    val covered = withContext(Dispatchers.IO) { validCoverFile(existing?.coverFile.orEmpty()) }
                    var failure: String? = null
                    var pending: TrackEnrichment? = null
                    var saved = false
                    val artSatisfied = covered || t.hasEmbeddedArt
                    if (!retry && artSatisfied && current.artist.isNotBlank() && current.album.isNotBlank() &&
                        (existing?.hasLyrics == true || t.localLyrics.isNotBlank())) {
                        db.remove(t.id)
                        state.value = state.value.copy(done=state.value.done+1,unfinished=state.value.unfinished-t.id,
                            failures=state.value.failures-t.id,review=state.value.review-t.id)
                        continue
                    }
                    state.value = state.value.copy(stage="在线查询 · ${current.title}")
                    try {
                        val online = app.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null
                        if (!online) failure = "离线，请联网重试"
                        else {
                            if (queried) delay(3100)
                            queried = true
                            ensureActive()
                            if (!enabled(app)) break
                            val result = service.enrich(current, allowCover = !t.hasEmbeddedArt)
                            ensureActive()
                            val restored = !covered && !existing?.coverUrl.isNullOrBlank() &&
                                existing?.coverUrl == result.coverUrl && result.hasCover
                            val next = when {
                                result.confidence >= 95 -> withContext(Dispatchers.IO) { supplement(t,existing,result) }
                                restored -> existing!!.copy(coverFile=result.coverFile, updatedAt=result.updatedAt)
                                else -> null
                            }
                            if (existing != EnrichmentStore.get(t.id)) failure = "资料已更新，跳过旧结果"
                            else if (next != null) {
                                val changed = existing == null || next.copy(source=existing.source,updatedAt=existing.updatedAt) != existing
                                saved = changed && EnrichmentStore.save(existing,next)
                                if (changed && !saved) failure = "资料已更新，跳过旧结果"
                                else if (!artSatisfied && !next.hasCover) failure =
                                    if (result.coverUrl.isBlank()) "未找到封面" else "封面下载或解码失败"
                            } else if (result.confidence > 0 || result.hasLyrics && existing?.hasLyrics != true) pending = result
                            else failure = if (!artSatisfied && result.coverUrl.isNotBlank()) "封面下载或解码失败"
                                else "无匹配结果"
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: java.io.IOException) { failure = "网络或查询服务失败" }
                    catch (_: IllegalArgumentException) { failure = "标题缺失或字段不适合在线查询" }
                    catch (_: Exception) { failure = "查询或保存失败" }
                    ensureActive()
                    val after = EnrichmentStore.get(t.id)
                    if (!saved && existing != after) {
                        pending = null
                        failure = null
                    } else if (failure != null && !saved) {
                        pending = entry.candidate
                    }
                    if (failure == null && pending == null) db.remove(t.id)
                    else db.put(listOf(MatchEntry(t, after).copy(queued=false, failure=failure, candidate=pending)))
                    if (after != EnrichmentStore.get(t.id)) {
                        pending=null
                        failure=null
                    }
                    val outcome = when {
                        failure != null -> failure
                        saved -> "已补全"
                        pending != null -> "待确认"
                        else -> "无变化"
                    }
                    withContext(Dispatchers.IO) { MatchHistory.add(app, t.id, outcome) }
                    val p = state.value
                    state.value = p.copy(done=p.done+1, unfinished=p.unfinished-t.id, saved=p.saved+if(saved) 1 else 0,
                        failures=if(failure!=null) p.failures+(t.id to failure) else p.failures-t.id,
                        review=if(pending!=null) p.review+(t.id to pending) else p.review-t.id)
                    if (failure == null || failure == "无匹配结果") {
                        memo.edit().putLong(t.id.toString(), System.currentTimeMillis()).apply()
                    }
                }
                state.value = state.value.copy(running=false,stage="已完成")
            } catch (e: CancellationException) { throw e }
            catch (_:Exception) { state.value=state.value.copy(running=false,stage="无法读取资料，请重试") }
        }
    }
}
