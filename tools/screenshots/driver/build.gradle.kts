/*
 * Screenshot driver: a development-only IDE plugin that opens the demo project in a sandboxed IDE, drives the
 * KMP Resources UI in-process (no OS-level mouse or keyboard events) and captures every shot of
 * tools/screenshots/shots.json with `screencapture`. Never published; started by tools/screenshots/run.sh.
 */
plugins {
    id("kmpres.kotlin-jvm")
    alias(libs.plugins.intelliJPlatform)
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        bundledPlugins("org.jetbrains.kotlin")
    }
}

intellijPlatform {
    buildSearchableOptions = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }
}

/** IDE the shots are taken in (default: the locally installed Android Studio). */
val screenshotIde = providers.gradleProperty("screenshots.ide").orElse("/Applications/Android Studio.app")
/** Copy of samples/demo prepared by run.sh; the shots change it (rename, undo), never the original. */
val screenshotProject = providers.gradleProperty("screenshots.project")
val screenshotOut = providers.gradleProperty("screenshots.out")
val screenshotOnly = providers.gradleProperty("screenshots.only").orElse("")
val screenshotHelper = providers.gradleProperty("screenshots.helper").orElse("")
val screenshotKeepOpen = providers.gradleProperty("screenshots.keepOpen").orElse("")
/** "e2e" runs the end-to-end scenarios (tools/e2e/run.sh) instead of the shots. */
val screenshotMode = providers.gradleProperty("screenshots.mode").orElse("")
val idePlugin = dependencies.project(":ide-plugin")

intellijPlatformTesting {
    runIde {
        register("screenshots") {
            localPath = screenshotIde.map { file(it) }
            plugins {
                localPlugin(idePlugin)
                // Gemini asks to sign in at startup; not needed for the shots.
                disablePlugins("com.google.tools.ij.aiplugin", "com.google.lightbuild.aiplugin")
            }
            task {
                argumentProviders += CommandLineArgumentProvider { listOf(screenshotProject.get()) }
                jvmArgumentProviders += CommandLineArgumentProvider {
                    listOf(
                        "-Dkmpres.screenshots.out=${screenshotOut.get()}",
                        "-Dkmpres.screenshots.only=${screenshotOnly.get()}",
                        "-Dkmpres.screenshots.helper=${screenshotHelper.get()}",
                        "-Dkmpres.screenshots.mode=${screenshotMode.get()}",
                        *listOfNotNull(screenshotKeepOpen.get().takeIf { it.isNotEmpty() }?.let { "-Dkmpres.screenshots.keepOpen=$it" }).toTypedArray(),
                        "-Didea.trust.all.projects=true",
                        "-Dide.mac.message.dialogs.as.sheets=false",
                        "-Djb.privacy.policy.text=<!--999.999-->",
                        "-Djb.consents.confirmation.enabled=false",
                        "-Dide.show.tips.on.startup.default.value=false",
                        "-Didea.initially.ask.config=never",
                        "-Ddisable.android.first.run=true",
                        "-Dnosplash=true",
                        "-Duser.language=en",
                        "-Duser.country=US",
                    )
                }
            }
        }
    }
}
