package com.cheji.askai

import java.util.concurrent.atomic.AtomicInteger

/** 进程级的小协调器：还有界面开着时，不结束进程（避免关闭后立刻再打开时误杀新界面）。 */
object App {
    val openScreens = AtomicInteger(0)
}
