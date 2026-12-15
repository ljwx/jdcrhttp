package com.jdcr.jdcrhttp

import kotlinx.coroutines.*
import org.junit.Test
import java.nio.file.Files

class NetworkDemoTest {
    @Test fun runDemoScenarios() = runBlocking {
        val dir = Files.createTempDirectory("http-demo").toFile()
        try {
            networkCases(dir).forEach {
                println(it.name)
                withTimeout(15_000) { withContext(Dispatchers.IO) { it.test() } }
            }
        } finally { dir.deleteRecursively() }
    }
}
