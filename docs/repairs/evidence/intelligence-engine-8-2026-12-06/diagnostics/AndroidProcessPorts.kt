package android.os
object SystemClock {
    fun elapsedRealtime(): Long = System.nanoTime() / 1000000
}
object Process {
    fun myPid(): Int = 1
}
