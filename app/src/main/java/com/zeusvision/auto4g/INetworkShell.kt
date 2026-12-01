package com.zeusvision.auto4g

/** Narrow command interface used by the LTE controller. */
fun interface INetworkShell {
    fun execute(command: String): String
}
