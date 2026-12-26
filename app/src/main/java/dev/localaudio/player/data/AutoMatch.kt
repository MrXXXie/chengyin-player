package dev.localaudio.player.data

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-process, opt-in queue. Only one request chain runs at a time. */
object AutoMatch {
    data class Progress(val running:Boolean=false, val done:Int=0, val total:Int=0,
        val saved:Int=0, val failed:Int=0, val review:Map<Long,TrackEnrichment> = emptyMap())
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var worker: Job? = null
    private val state = MutableStateFlow(Progress())
    val progress = state.asStateFlow()
    fun enabled(context: Context) = context.getSharedPreferences("matching",0).getBoolean("enabled",false)
    fun cancel() {
        worker?.cancel()
        worker=null
        state.value=state.value.copy(running=false)
    }
    fun accept(id:Long) { state.value=state.value.copy(review=state.value.review-id) }
    fun start(context:Context, tracks:List<TrackEntity>, retry:Boolean=false) {
        val app=context.applicationContext
        if (!enabled(app)) return
        cancel()
        val memo=app.getSharedPreferences("match_times",0)
        val now=System.currentTimeMillis()
        val batch=tracks.filter { t ->
            t.mimeType!="audio/x-dsd-iso" && EnrichmentStore.get(t.id)==null && t.title.isNotBlank() &&
                (t.album.isBlank() || t.artist.isBlank() || t.localLyrics.isBlank()) &&
                listOf(t.title,t.artist,t.album).all(MatchRules::safe) &&
                (retry || now-memo.getLong(t.id.toString(),0)>86400000)
        }
        val service=OnlineMetadataService(app)
        state.value=Progress(true,total=batch.size,review=state.value.review)
        worker=scope.launch {
            for(t in batch) {
                delay(3500)
                if (!enabled(app)) break
                if (EnrichmentStore.get(t.id)!=null) {
                    state.value=state.value.copy(done=state.value.done+1)
                    continue
                }
                val result=runCatching { service.enrich(t) }.getOrNull()
                ensureActive()
                val old=state.value
                var next=old.copy(done=old.done+1)
                if(EnrichmentStore.get(t.id)==null) {
                    if(result==null || result.confidence==0 && !result.hasLyrics) next=next.copy(failed=old.failed+1)
                    else if(result.confidence<95) next=next.copy(review=old.review+(t.id to result))
                    else {
                        val v=result.copy(title=t.title,artist=t.artist.ifBlank { result.artist },
                            album=t.album.ifBlank { result.album },source="自动 · "+result.source)
                        try {
                            if (EnrichmentStore.saveIfNew(v)) next=next.copy(saved=old.saved+1,review=old.review-t.id)
                        } catch(e:CancellationException) { throw e }
                        catch(_:Exception) { next=next.copy(failed=old.failed+1) }
                    }
                }
                ensureActive()
                memo.edit().putLong(t.id.toString(),System.currentTimeMillis()).apply()
                state.value=next
            }
            state.value=state.value.copy(running=false)
        }
    }
}
