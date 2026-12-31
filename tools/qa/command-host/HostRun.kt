package g08
import android.content.*
import dev.localaudio.player.audio.*
import dev.localaudio.player.playback.*
import dev.localaudio.player.data.playlist.PlaylistStore
import java.util.concurrent.TimeUnit
val c=Context();val a="dev.localaudio.player.API_COMMAND"
fun fire(cmd:Int,vararg args:Pair<String,Any?>):BroadcastReceiver.Result{val r=CommandReceiver(); r.onReceive(c,Intent(a,mapOf("cmd" to cmd,*args)));return r.result}
fun send(cmd:Int,vararg args:Pair<String,Any?>){check(fire(cmd,*args).done.await(8,TimeUnit.SECONDS))}
fun row(n:String,ok:Boolean){println(n+","+(if(ok)"PASS" else "FAIL"))}
fun main(){
 println("case,result"); val p=P();PlaybackService.commandPlayer=p
 send(1);row("1-toggle-play",p.playWhenReady);send(1);row("1-toggle-pause",!p.playWhenReady);send(3);row("3-resume",p.playWhenReady);send(2);row("2-pause",!p.playWhenReady)
 send(4);send(5);row("4-next",p.next==1);row("5-prev",p.prev==1)
 send(8);row("8-repeat-all",p.repeatMode==2);send(9);row("9-shuffle",p.shuffleModeEnabled);send(9);row("9-unshuffle",!p.shuffleModeEnabled)
 send(15,"pos" to 12);row("15-seconds-to-ms",p.position==12000L);send(15,"pos" to -1);send(15,"pos" to Long.MAX_VALUE);send(15,"pos" to null);row("15-invalid-ignore",p.position==12000L)
 p.playWhenReady=true;send(17,"seconds" to 1);send(17,"seconds" to 0);Thread.sleep(1150);row("17-cancel",p.playWhenReady)
 send(17,"seconds" to 1);Thread.sleep(1150);row("17-current-session",!p.playWhenReady)
 val q=P();q.playWhenReady=true;p.playWhenReady=true;send(17,"seconds" to 1);PlaybackService.commandPlayer=null;PlaybackService.commandPlayer=q;Thread.sleep(1150);row("17-new-session-not-paused-by-old-timer",q.playWhenReady);PlaybackService.commandPlayer=p
 for(toEnd in listOf(false,true)){
     PlaybackService.commandPlayer=p; p.playWhenReady=true;q.playWhenReady=true
     send(17,"seconds" to 1,"play_to_end" to toEnd)
     CommandReceiver.followMixerHandoff(p,q);PlaybackService.commandPlayer=q
     Thread.sleep(1140)
     row("17-same-session-mix-handoff-$toEnd",p.playWhenReady &&
         (if(toEnd) q.playWhenReady && q.pauseAtEndOfMediaItems else !q.playWhenReady))
     send(17,"seconds" to 0)
 };PlaybackService.commandPlayer=p
 p.playWhenReady=true;send(17,"seconds" to 1,"play_to_end" to true);Thread.sleep(1150);row("17-enable-pause-at-end",p.pauseAtEndOfMediaItems);p.playWhenReady=false;Thread.sleep(180);row("17-restore-pause-at-end",!p.pauseAtEndOfMediaItems)
 val pl=c.getSharedPreferences("playlists",0);send(18,"id" to 7L);send(18,"id" to 7L);row("18-idempotent-add",PlaylistStore.readAll(pl)["收藏"]==listOf(7L));send(19,"id" to 7L);row("19-remove",PlaylistStore.readAll(pl)["收藏"].isNullOrEmpty())
 val rt=c.getSharedPreferences("ratings",0);send(21);row("21-current-id",rt.getInt("7",-1)==5);send(21);row("21-toggle",rt.getInt("7",-1)==0);send(24,"rating" to 4,"id" to 8L);row("24-explicit-id",rt.getInt("8",-1)==4);send(24,"rating" to 10,"id" to 8L);row("24-out-of-range-ignore",rt.getInt("8",-1)==4)
 send(50,"preset" to "pr:2");row("50-preset",DspStore.state.value.key=="pr:2");send(50,"preset" to "missing");row("50-missing-keeps-prior",DspStore.state.value.key=="pr:2")
 val slow=fire(50,"preset" to "slow");Thread.sleep(35);send(50,"preset" to "current");check(slow.done.await(8,TimeUnit.SECONDS));row("50-older-lookup-cannot-overwrite-current",DspStore.state.value.key=="current")
 send(51,"gains" to List(10){it.toString()}.joinToString(","));row("51-csv",DspStore.state.value.graphicGains.last()==9f)
 send(52,"band" to 3,"gain" to -3f);row("52-edit",DspStore.state.value.graphicGains[3]==-3f)
 val before=DspStore.state.value;for(g in listOf(Float.NaN,Float.POSITIVE_INFINITY,17f))send(52,"band" to 3,"gain" to g)
 send(51,"gains" to "NaN,0,0,0,0,0,0,0,0,0");send(51,"gains" to "abc");row("51-52-nonfinite-gain-invalid",DspStore.state.value==before)
 send(53,"enabled" to true);row("53-set",DspStore.state.value.enabled);send(53);row("53-absent-field-ignore",DspStore.state.value.enabled);send(53,"enabled" to false);row("53-disable",!DspStore.state.value.enabled)
 p.position=7777;send(15,"pos" to Double.NaN);row("15-nonfinite-ignored",p.position==7777L)
 send(24,"id" to 8L,"rating" to Double.NaN);row("24-nonfinite-ignored",rt.getInt("8",-1)==4)
 send(52,"band" to Int.MAX_VALUE.toLong()+1,"gain" to 2f);row("52-large-index-rejected",DspStore.state.value.graphicGains==before.graphicGains)
 val refs=(1..100).map{ fire(18,"id" to (1000L+it)) };check(refs.all{it.done.await(10,TimeUnit.SECONDS)});row("18-100-serial-pending-calls",PlaylistStore.readAll(pl)["收藏"]?.size==100)
 PlaybackService.commandPlayer=null;send(3);send(2);send(4);send(5);send(15,"pos" to 1);row("no-session-no-mixer-create",PlaybackService.commandPlayer==null)
 UsbDirectStore.snap=Usb(true,true,false);send(2);row("usb-pause-active",UsbDirectPlayer.log=="pause");send(4);row("usb-next",UsbDirectPlayer.log=="step:true");send(15,"pos" to 11);row("usb-seek",UsbDirectPlayer.log=="seek:11000")

 val first=Any();val second=Any(); DirectService.commandOwner=first;UsbDirectPlayer.log="initial"
 send(17,"seconds" to 1);DirectService.commandOwner=null;DirectService.commandOwner=second;Thread.sleep(1120)
 row("17-usb-destroy-recreate",UsbDirectPlayer.log=="initial")
 send(17,"seconds" to 1);Thread.sleep(1120);row("17-usb-current-can-pause",UsbDirectPlayer.log=="pause")
 UsbDirectPlayer.log="guard";send(17,"seconds" to 1,"play_to_end" to true);Thread.sleep(1080)
 UsbDirectStore.snap=Usb(true,true,false,99L);Thread.sleep(260);row("17-usb-skip-does-not-pause-next-track",UsbDirectPlayer.log=="guard")
 UsbDirectStore.snap=Usb();DirectService.commandOwner=null;PlaybackService.commandPlayer=p;p.playWhenReady=true
 send(17,"seconds" to 1,"play_to_end" to true);Thread.sleep(1080)
 send(17,"seconds" to 2);row("17-rearm-releases-old-end-gate",!p.pauseAtEndOfMediaItems)
 send(17,"seconds" to 0);p.position=7777
 val params=listOf<Number>(Double.NaN,Float.NEGATIVE_INFINITY,-0.1,0.5,Double.POSITIVE_INFINITY,Long.MAX_VALUE,4294967296L)
 for(v in params){send(15,"pos" to v); send(24,"id" to 8L,"rating" to v);send(52,"band" to v,"gain" to 1)}
 row("integral-range-props",p.position==7777L && rt.getInt("8",-1)==4 && DspStore.state.value.graphicGains==before.graphicGains)
 send(24,"id" to "bad","rating" to 3);row("24-invalid-explicit-id-never-falls-back",rt.getInt("7",-1)==0)
 send(15,"pos" to 864000.0);row("15-max-exact-seconds",p.position==864000000L)
 send(53,"enabled" to true);send(53,"enabled" to "false");row("53-invalid-boolean-no-change",DspStore.state.value.enabled)
 send(52,"band" to 0,"gain" to Math.nextUp(12.0));row("52-reject-rounded-out-of-bounds",DspStore.state.value.graphicGains[0]==before.graphicGains[0])
 val old=fire(50,"preset" to "slow");Thread.sleep(35);send(52,"band" to Double.NaN,"gain" to 1)
 check(old.done.await(8,TimeUnit.SECONDS));row("invalid-field-does-not-supersede-valid-lookup",DspStore.state.value.key=="slow")
 MediaEndPolicy.gap(p,true);p.playWhenReady=true;send(17,"seconds" to 1,"play_to_end" to true);Thread.sleep(1080)
 row("17-nested-sleep-and-mixer-gap",MediaEndPolicy.sleeping(p)&&p.pauseAtEndOfMediaItems)
 send(17,"seconds" to 0);row("17-cancel-preserves-independent-gap",!MediaEndPolicy.sleeping(p)&&p.pauseAtEndOfMediaItems)
 MediaEndPolicy.gap(p,false);row("17-release-last-ends-gate",!p.pauseAtEndOfMediaItems)
 UsbDirectStore.snap=Usb(true,true,false,7L,2000L,1999L);DirectService.commandOwner=Any()
 UsbDirectPlayer.log="not-paused";UsbDirectPlayer.beforeTimerPause={UsbDirectPlayer.track=Any()}
 send(17,"seconds" to 1,"play_to_end" to true);Thread.sleep(1110)
 row("17-final-pause-rechecks-identical-id-new-track-under-queue-lock",UsbDirectPlayer.log=="not-paused")
 UsbDirectStore.snap=Usb();DirectService.commandOwner=null;PlaybackService.commandPlayer=p;p.playWhenReady=false
 for(toEnd in listOf(false,true)) {
     val token=MediaEndPolicy.interruption(p)
     send(17,"seconds" to 1,"play_to_end" to toEnd);Thread.sleep(1130)
     row("17-gap-pause-intent-survives-sleep-lease-$toEnd",token!==MediaEndPolicy.interruption(p)&&!p.playWhenReady)
 }
 val token=MediaEndPolicy.interruption(p);send(2)
 row("2-explicit-pause-invalidates-pending-gap",token!==MediaEndPolicy.interruption(p))
 val controller = androidx.media3.session.MediaController()
 PlaybackService.commandPlayer=p; CommandReceiver.connect(controller)
 send(15,"pos" to 8);row("controller-preferred",controller.position==8000L && p.position!=8000L)
 controller.isConnected=false;send(15,"pos" to 9);row("disconnected-controller-uses-service",p.position==9000L)
 CommandReceiver.disconnect(controller);p.mediaItemCount=0;p.playWhenReady=false
 send(3);row("empty-queue-never-starts",!p.playWhenReady)
 send(53,"enabled" to false);send(50,"preset" to "pr:2");row("50-preset-does-not-enable-bypass",!DspStore.state.value.enabled)
 send(51,"gains" to List(10){"0"}.joinToString(","));row("51-edit-does-not-enable-bypass",!DspStore.state.value.enabled)
 val t=fire(50,"preset" to "slow");Thread.sleep(40);DspStore.state.value=DspStore.state.value.copy(key="local-edit")
 check(t.done.await(8,TimeUnit.SECONDS));row("50-local-edit-wins-during-lookup",DspStore.state.value.key=="local-edit")
 send(50,"preset" to "q".repeat(257));row("50-oversized-key-no-op",DspStore.state.value.key=="local-edit")
 p.playWhenReady=true;send(17,"seconds" to 1);UsbDirectStore.snap=Usb(enabled=true,active=false);Thread.sleep(1120)
 row("17-system-timer-does-not-target-new-idle-usb-route",p.playWhenReady);UsbDirectStore.snap=Usb()
}
