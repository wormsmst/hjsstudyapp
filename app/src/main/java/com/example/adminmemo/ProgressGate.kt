package com.example.adminmemo

/** 화면과 클라우드 반영이 같은 학습 기록을 동시에 고치지 않게 한다. */
object ProgressGate {
    inline fun <T> run(block: () -> T): T = synchronized(this) { block() }
}
