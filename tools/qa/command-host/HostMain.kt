package g08
import kotlinx.coroutines.*
import kotlinx.coroutines.internal.MainDispatcherFactory
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.Executors
@OptIn(InternalCoroutinesApi::class)
class Factory:MainDispatcherFactory{override val loadPriority=100;override fun createDispatcher(allFactories:List<MainDispatcherFactory>)=M;override fun hintOnError()="qa"}
object M:MainCoroutineDispatcher(){val q=Executors.newSingleThreadExecutor{r->Thread(r,"test-main").apply{isDaemon=true}};override val immediate get()=this;override fun dispatch(context:CoroutineContext,block:Runnable){q.execute(block)}}
