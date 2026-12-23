package com.vysp3r.anthology

/** Fixed labels and monotonic durations only: no identity, media or capability data. */
class MusicStartupTiming(private val clock:()->Long,private val emit:(String)->Unit) {
    private var started:Long?=null
    private var trigger="selection"
    private var source="stream"
    private val stages=mutableSetOf<String>()
    fun active()=started!=null
    fun start(requestedAt:Long=clock(),kind:String="selection") {
        finish("aborted")
        require(kind in setOf("selection","resume","automatic","recovery","offline"))
        val now=clock()
        started=requestedAt.takeIf { it in (now-60000).coerceAtLeast(0)..now } ?: now
        trigger=kind;source="stream";stages.clear()
    }
    fun source(value:String) { require(value in setOf("stream","local","prepared"));source=value }
    fun stage(value:String) {
        require(value in setOf("source-ready","decoder-ready"))
        if(active() && stages.add(value)) record(value,"ok")
    }
    fun finish(status:String="ok") {
        require(status in setOf("ok","aborted","error","timeout"))
        if(!active()) return
        record("first-progress",status);started=null
    }
    private fun record(stage:String,status:String) {
        val elapsed=(clock()-requireNotNull(started)).coerceIn(0,120000)
        emit("Music timing stage=android-$stage durationMs=$elapsed status=$status trigger=$trigger source=$source")
    }
}
