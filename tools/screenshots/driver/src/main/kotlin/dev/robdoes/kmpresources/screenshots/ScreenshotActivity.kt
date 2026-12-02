package dev.robdoes.kmpresources.screenshots

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime

/**
 * Entry point: active only when the IDE was started with `-Dkmpres.screenshots.out=<dir>` (see run.sh). Takes the
 * shots (all, or those listed in `-Dkmpres.screenshots.only`), writes `driver.log` and `result.txt` next to them and
 * quits the IDE.
 */
internal class ScreenshotActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        val out = System.getProperty("kmpres.screenshots.out")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        val only = System.getProperty("kmpres.screenshots.only").orEmpty().split(',').map(String::trim).filter(String::isNotEmpty).toSet()
        out.mkdirs()
        val logFile = File(out, "driver.log").apply { writeText("") }
        val log: (String) -> Unit = { line -> logFile.appendText("${LocalTime.now().withNano(0)} $line\n") }

        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            val failures = mutableListOf<String>()
            try {
                val shots = Shots(Ui(project, out, log), log)
                shots.prepare()
                for ((id, shot) in shots.all) {
                    if (only.isNotEmpty() && id !in only) continue
                    log("--- $id")
                    try {
                        shot()
                    } catch (t: Throwable) {
                        failures += "$id: ${t.message}"
                        log("FAILED $id: ${t.stackTraceToString()}")
                    }
                    runCatching { shots.ui.clean() }
                }
            } catch (t: Throwable) {
                failures += "setup: ${t.message}"
                log("FAILED setup: ${t.stackTraceToString()}")
            } finally {
                File(out, "result.txt").writeText(if (failures.isEmpty()) "OK\n" else failures.joinToString("\n", postfix = "\n"))
                log("done, ${failures.size} failure(s)")
                if (System.getProperty("kmpres.screenshots.keepOpen") == null) {
                    withContext(Dispatchers.EDT) { ApplicationManager.getApplication().exit(true, true, false) }
                }
            }
        }
    }
}
