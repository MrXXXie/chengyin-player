package dev.localaudio.player

import android.app.Instrumentation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.localaudio.player.ui.PlayerSeekRail
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** Exercises the shipping composable with a recording (not playing) transport on a QA emulator. */
internal class PlayerSeekUiProbe(private val runner: Instrumentation) {
    fun run(report: StringBuilder) {
        check(android.os.Build.HARDWARE in setOf("ranchu","goldfish"))
        val ui=ProbeUi(runner)
        val count=AtomicInteger()
        val last=AtomicLong(-1L)
        val item=mutableLongStateOf(701L)
        val occurrence=mutableIntStateOf(4)
        val total=52L*60*1000
        val activity=ui.start() as MainActivity
        try {
            runner.runOnMainSync {
                activity.setContent {
                    Box(Modifier.fillMaxSize().padding(horizontal=20.dp),contentAlignment=Alignment.Center) {
                        PlayerSeekRail(item.longValue,null,75000L,total,false,true,Color.White,Color.Gray,{
                            last.set(it); count.incrementAndGet()
                        },occurrence=occurrence.intValue)
                    }
                }
            }
            fun rail()=ui.await("seek rail") { it.contentDescription?.toString()=="播放进度" }
            val rect=Rect().also { rail().getBoundsInScreen(it) }
            check(rect.width()>120 && rect.height()>0)
            val d=activity.resources.displayMetrics.density
            val y=rect.exactCenterY()
            val left=rect.left.toFloat()
            val inset=8*d
            val span=rect.width()-2*inset
            fun x(f:Float)=left+inset+span*f
            fun inject(down:Long, action:Int, x:Float, py:Float=y) {
                val ev=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,py,0)
                try {
                    ev.source=InputDevice.SOURCE_TOUCHSCREEN
                    check(ui.automation.injectInputEvent(ev,true))
                } finally { ev.recycle() }
            }
            fun settle()=runner.waitForIdleSync()
            var t=SystemClock.uptimeMillis()
            inject(t,MotionEvent.ACTION_DOWN,left+1); inject(t,MotionEvent.ACTION_UP,left+1); settle()
            check(count.get()==1 && last.get()==0L)
            t=SystemClock.uptimeMillis()
            inject(t,MotionEvent.ACTION_DOWN,rect.right-1f); inject(t,MotionEvent.ACTION_UP,rect.right-1f); settle()
            check(count.get()==2 && last.get()==total)
            report.appendLine("PASS touch endpoints, 52-minute timeline; viewport=$rect")

            t=SystemClock.uptimeMillis()
            inject(t,MotionEvent.ACTION_DOWN,x(.2f))
            for(i in 1..30) inject(t,MotionEvent.ACTION_MOVE,x(.2f+.5f*i/30))
            check(count.get()==2) { "Unexpected seek before release" }
            inject(t,MotionEvent.ACTION_UP,x(.7f)); settle()
            check(count.get()==3 && abs(last.get()-(total*.7).toLong())<2000)
            report.appendLine("PASS 30 move events: zero seek during preview and one on release")

            t=SystemClock.uptimeMillis()
            inject(t,MotionEvent.ACTION_DOWN,x(.2f)); inject(t,MotionEvent.ACTION_MOVE,x(.5f))
            inject(t,MotionEvent.ACTION_CANCEL,x(.5f)); settle()
            check(count.get()==3) { "Cancel committed a seek" }
            t=SystemClock.uptimeMillis()
            inject(t,MotionEvent.ACTION_DOWN,x(.2f)); inject(t,MotionEvent.ACTION_MOVE,x(.5f))
            runner.runOnMainSync { item.longValue++ }
            settle()
            // Wait until the replacement composition has passed a display frame before releasing.
            runner.runOnMainSync { activity.window.decorView.invalidate() }
            SystemClock.sleep(100)
            inject(t,MotionEvent.ACTION_UP,x(.7f)); settle()
            check(count.get()==3) { "Seek leaked to the replacement track" }
            report.appendLine("PASS touch cancellation and track replacement in mid-drag")

            t=SystemClock.uptimeMillis()
            inject(t,MotionEvent.ACTION_DOWN,x(.2f)); inject(t,MotionEvent.ACTION_MOVE,x(.5f))
            runner.runOnMainSync { occurrence.intValue++ }
            settle()
            SystemClock.sleep(100)
            inject(t,MotionEvent.ACTION_UP,x(.7f)); settle()
            check(count.get()==3) { "Seek leaked to a repeated occurrence of the same track" }
            report.appendLine("PASS identical track id and duration, different queue occurrence cancels old drag")

            val args=Bundle().apply { putFloat(Node.ACTION_ARGUMENT_PROGRESS_VALUE,.25f) }
            val node=rail()
            report.appendLine("Accessibility before: callbacks=${count.get()} last=${last.get()} range=${node.rangeInfo?.current} enabled=${node.isEnabled} actions=${node.actionList.map { it.id }}")
            check(node.className?.toString()=="android.widget.SeekBar") { "Not an accessible seek bar: ${node.className}" }
            check(node.rangeInfo?.let { it.min==0f && it.max==1f && it.current in 0f..1f }==true)
            check(node.actionList.any { it.id==Node.AccessibilityAction.ACTION_SET_PROGRESS.id })
            check(node.performAction(Node.AccessibilityAction.ACTION_SET_PROGRESS.id,args))
            // Accessibility bridge dispatches actions across Binder. Wait for the callback, not just
            // the instrumentation thread waking up; then allow any duplicate dispatch to surface.
            val deadline=SystemClock.uptimeMillis()+1500
            while(count.get()<4 && SystemClock.uptimeMillis()<deadline) SystemClock.sleep(20)
            settle()
            SystemClock.sleep(100)
            report.appendLine("Accessibility after: callbacks=${count.get()} last=${last.get()} expected=${total/4}")
            check(count.get()==4 && abs(last.get()-total/4)<=1)
            report.appendLine("PASS accessibility set-progress emits one correctly scaled seek")
        } finally { runner.runOnMainSync { activity.finishAndRemoveTask() } }
    }
}
