package ai.kohala.mobile

import kotlin.system.exitProcess

/**
 * Zero-dependency test runner: runs every registered test, prints a
 * per-test line, and exits non-zero on any failure. Invoked by
 * `scripts/test.sh` (also works under Gradle as a JavaExec task).
 */
fun main() {
    val suites: List<Pair<String, List<Pair<String, () -> Unit>>>> = listOf(
        "SseParserTests" to SseParserTests.tests,
        "AuthTests" to AuthTests.tests,
        "ClientTests" to ClientTests.tests,
        "TransportIntegrationTests" to TransportIntegrationTests.tests,
    )
    var passed = 0
    var failed = 0
    for ((suite, tests) in suites) {
        for ((name, test) in tests) {
            try {
                test()
                passed++
                println("PASS $suite.$name")
            } catch (t: Throwable) {
                failed++
                println("FAIL $suite.$name: ${t.message}")
            }
        }
    }
    println()
    println("$passed passed, $failed failed")
    if (failed > 0) exitProcess(1)
}
