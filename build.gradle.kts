import com.adarshr.gradle.testlogger.theme.ThemeType
import de.undercouch.gradle.tasks.download.Download
import groovy.json.JsonSlurper
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.jetbrains.changelog.Changelog
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.InstrumentCodeTask
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.konan.properties.loadProperties

loadPlatformProperties()

buildscript {
    dependencies {
        classpath("org.commonmark:commonmark:0.22.0")
    }

    repositories {
        mavenCentral()
    }
}

plugins {
    idea
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform") version "2.17.0"
    id("org.jetbrains.changelog") version "2.2.1"
    id("com.adarshr.test-logger") version "4.0.0"
    id("de.undercouch.download") version "5.6.0"

    kotlin("plugin.lombok")
}

val pluginVersionString = prop("pluginVersion")
val lombokVersion = prop("lombokVersion")
val ideVersion = prop("ideVersion")

group = "appland.appmap"
version = pluginVersionString

val platformVersion = prop("platformVersion").toInt()

// Bundled plugins that com.intellij.java requires but that the Gradle plugin no longer pulls in
// transitively (JetBrains/intellij-platform-gradle-plugin#1930), so the Java plugin is excluded from
// the 262+ test sandbox and its services (JavaDirectoryService, JavaAwareProjectJdkTable, run-config
// types) never register. There is no catch-all/"full IDE" test mode, so we list them explicitly.
// To refresh after a platform bump: run tests, look for "'Java' ... excluded" / "X is not resolved"
// in the sandbox log, and add the plugin owning module X (`printBundledPlugins` lists the IDs).
val javaTestCompanionPlugins = listOfNotNull(
    "intellij.structureView.plugin",
    "intellij.bookmarks.plugin",
    "intellij.testRunner.plugin",
    "intellij.todo.plugin",
    "intellij.structuralSearch.plugin",
    // 2026.3 dissolved this one again: its library modules are no longer owned by a plugin.
    "intellij.libraries.misc.plugin".takeIf { platformVersion < 263 },
    // 2026.3 moved the Maven resolver used by intellij.java.ui into a plugin of its own.
    "intellij.java.aetherDependencyResolver.plugin".takeIf { platformVersion >= 263 },
    "com.intellij.copyright",
    "org.jetbrains.plugins.terminal",
    "XPathView",
)

// The Problems View plugin, extracted from the core platform in 2026.3. The same ID is what the
// platform resolves the optional `<depends>` in appmap-core.xml against.
val problemsViewPlugin = "com.intellij.problemsView"

// 2026.3 also split these out of the core plugin into modules with their own classloaders, so they
// are no longer on the default compile and test classpath, and are requested here.
val platform263Modules = listOf(
    "intellij.platform.builtInServer.impl", // org.jetbrains.ide.RestService
    "intellij.platform.externalSystem", // ExternalSystemTaskExecutionSettings
    "intellij.platform.externalSystem.impl", // ExternalSystemRunConfiguration
    "intellij.platform.vcs.core", // VcsException
)

val isCI = System.getenv("CI") == "true"
// Make the IDE artifact choice explicit in build logs: CI uses the multi-OS ZIP (see the
// intellijPlatform dependency block), local dev uses the complete OS-specific installer.
logger.lifecycle("IntelliJ Platform IDE artifact: ${if (isCI) "multi-OS ZIP (CI)" else "installer (local)"}")
val agentOutputPath = rootProject.layout.buildDirectory.asFile.get()
    .resolve("appmap-java-agent")
    .resolve("appmap-agent.jar")
val githubToken = System.getenv("GITHUB_TOKEN").takeUnless(String::isNullOrEmpty)

val webviewDir = rootDir.resolve("appland-webview")
// Yarn ships with the repository, so building the webview bundle needs nothing but Node on PATH.
// The pinned release is read from .yarnrc.yml so that file stays the single source of truth for
// the Yarn version: bumping it there is enough, with no second place to keep in sync.
val vendoredYarn = webviewDir.resolve(
    Regex("""^yarnPath:\s*(\S+)""", RegexOption.MULTILINE)
        .find(webviewDir.resolve(".yarnrc.yml").readText())
        ?.groupValues?.get(1)
        ?: error("`yarnPath` is not defined in appland-webview/.yarnrc.yml")
)
// Patches and plugins change what gets installed, and therefore what gets bundled, but neither is
// visible in yarn.lock until an install regenerates it -- so track them directly rather than rely
// on the lockfile standing in for them. Purely defensive today: neither directory exists yet, but
// .gitignore un-ignores both, so the setup anticipates them. .yarn/sdks is deliberately left out:
// it is editor tooling for the IDE's TypeScript support and has no effect on the build.
val yarnPatchesAndPlugins = fileTree(webviewDir.resolve(".yarn")) {
    include("patches/**", "plugins/**")
}

allprojects {
    apply {
        plugin("org.jetbrains.kotlin.jvm")
        plugin("org.jetbrains.kotlin.plugin.lombok")
        plugin("idea")
        plugin("com.adarshr.test-logger")

        plugin("org.jetbrains.intellij.platform.module")
    }

    repositories {
        mavenCentral()
        intellijPlatform {
            defaultRepositories()
        }
    }

    val testOutput = configurations.create("testOutput")
    dependencies {
        intellijPlatform {
            // On CI, resolve the cross-platform (multi-OS) ZIP distribution so the downloaded
            // IDE can be cached once and shared across all OS runners (see the IDE cache steps
            // in .github/workflows/build.yml). The ZIP is an incomplete runtime distribution:
            // it omits the JBR and some native components (JCEF, platform-daemon). That's fine
            // for headless tests -- the JBR is resolved separately by Gradle (the OS-specific
            // com.jetbrains:jbr artifact, kept in the Gradle cache, not the IDE cache), and the
            // missing natives aren't exercised. Locally, use the OS-specific installer, which is
            // a complete, runnable IDE (bundled JBR + JCEF + platform-daemon natives), so runIde
            // works on recent (2026+) builds where the ZIP fails to launch.
            when {
                // 2025.3+ is only available as a unified build
                platformVersion >= 253 -> intellijIdea(ideVersion) { useInstaller = !isCI }
                else -> intellijIdeaCommunity(ideVersion) { useInstaller = !isCI }
            }

            // using "Bundled" to gain access to the Java plugin's test classes
            testFramework(TestFrameworkType.Platform)
            testFramework(TestFrameworkType.Bundled)
            if (project.name == "plugin-java") {
                testFramework(TestFrameworkType.Plugin.Java)
            }

            bundledModule("intellij.platform.collaborationTools")
            bundledModule("intellij.platform.vcs.impl")
            bundledPlugins("com.intellij.modules.json")

            // 2025.3 extracted OAuth support into modules
            if (platformVersion >= 253) {
                bundledModule("intellij.platform.collaborationTools.auth.base")
                bundledModule("intellij.platform.collaborationTools.auth")
                bundledModule("intellij.platform.vcs.dvcs")
                bundledModule("intellij.platform.vcs.dvcs.impl")
                bundledModule("com.intellij.modules.jcef")
            }

            // 2026.3 moved the Problems View out of the core platform into a bundled plugin of its
            // own, so com.intellij.analysis.problemsView.* is no longer on the default compile and
            // test classpath; see platform263Modules for the same move applied to platform modules.
            // Conditional because older platforms have neither the plugin ID nor the split modules.
            // The runtime side of the move is handled by the optional dependency in appmap-core.xml.
            if (platformVersion >= 263) {
                bundledPlugin(problemsViewPlugin)
                bundledModules(platform263Modules)
                // 2026.3 ships idea_rt.jar (com.intellij.rt.execution.junit.*) with the Java plugin
                // instead of the core platform, and the platform test framework needs it to start.
                testBundledPlugin("com.intellij.java")
                // pty4j became a bundled plugin, too; without it the platform does not register
                // LocalProcessService, which every OSProcessHandler needs to run a process.
                testBundledPlugin("com.intellij.modules.pty4j")
            }
            bundledPlugin("Git4Idea")
        }

        compileOnly("com.google.code.findbugs:jsr305:3.0.2")

        implementation("org.yaml:snakeyaml:2.7")

        // https://mvnrepository.com/artifact/junit/junit
        testImplementation("junit:junit:4.13.2")

        // http://wiremock.org, Apache 2 license
        testImplementation("org.wiremock:wiremock:3.5.4")

        // Project Lombok, only for compilation
        compileOnly("org.projectlombok:lombok:$lombokVersion")
        annotationProcessor("org.projectlombok:lombok:$lombokVersion")

        // share test classes of plugin-core with other Gradle modules
        testOutput(sourceSets.getByName("test").output)
        if (project.name != "plugin-core") {
            testImplementation(project(":plugin-core", "testOutput"))
        }

        // Subproject test-integration must not get our additional test dependencies
        // because mockserver is conflicting with the SDK's bundled library versions.
        // See https://github.com/getappmap/appmap-intellij-plugin/pull/794.
        if (!project.name.startsWith("tests-")) {
            // https://mvnrepository.com/artifact/org.mock-server/mockserver-junit-rule
            testImplementation("org.mock-server:mockserver-junit-rule:5.15.0")
        }
    }

    intellijPlatform {
        instrumentCode = false

        // Cache extracted IDE distributions in a stable, OS-agnostic directory
        // (.intellijPlatform/ides/<type>-<version>) instead of relying solely on
        // Gradle's transform cache. This lets CI restore the IDE across runs and
        // share a single cache entry across OS runners for a given version (the ZIP
        // is OS-agnostic). See the IDE cache steps in .github/workflows/build.yml.
        caching {
            ides {
                enabled = true
            }
        }
    }

    val jvmVersion = when {
        platformVersion >= 262 -> "25"
        else -> "21"
    }

    // https://plugins.jetbrains.com/docs/intellij/setting-up-theme-environment.html#add-jdk-and-intellij-platform-plugin-sdk
    configure<JavaPluginExtension> {
        sourceCompatibility = JavaVersion.toVersion(jvmVersion)
        targetCompatibility = JavaVersion.toVersion(jvmVersion)
    }

    tasks {
        compileKotlin {
            compilerOptions.jvmTarget.set(JvmTarget.fromTarget(jvmVersion))
        }

        compileTestKotlin {
            compilerOptions.jvmTarget.set(JvmTarget.fromTarget(jvmVersion))
        }

        processTestResources {
            dependsOn(":copyPluginAssets")
            from(rootProject.layout.buildDirectory.dir("appmap-assets")) {
                into("")
                include("**/*")
            }
        }

        named("verifyPluginProjectConfiguration") {
            dependsOn(":copyPluginAssets")
            onlyIf { project == rootProject }
        }

        withType<PrepareSandboxTask>().configureEach {
            dependsOn(":copyPluginAssets")
            from(rootProject.layout.buildDirectory.dir("appmap-assets")) {
                into(rootProject.name)
                include("**/*")
            }
        }

        withType<InstrumentCodeTask>().configureEach {
            onlyIf { false }
        }

        // Target to execute tests, which are incompatible with the AppMap agent.
        // Only tests with category "appland.WithoutAppMapAgent" are executed.
        val testWithoutAgent by intellijPlatformTesting.testIde.registering {
            type = when {
                platformVersion >= 253 -> IntelliJPlatformType.IntellijIdea
                else -> IntelliJPlatformType.IntellijIdeaCommunity
            }
            version = ideVersion

            testFramework(TestFrameworkType.Platform)
            testFramework(TestFrameworkType.Bundled)
            if (project.name == "plugin-java") {
                testFramework(TestFrameworkType.Plugin.Java)
            }

            plugins {
                bundledModule("intellij.platform.collaborationTools")
                bundledModule("intellij.platform.vcs.impl")
                bundledPlugins("com.intellij.modules.json")

                // 2025.3 extracted OAuth support into modules
                if (platformVersion >= 253) {
                    bundledModule("intellij.platform.collaborationTools.auth.base")
                    bundledModule("intellij.platform.collaborationTools.auth")
                }

                // see the same dependencies in the main `intellijPlatform` block
                if (platformVersion >= 263) {
                    bundledPlugin(problemsViewPlugin)
                    bundledModules(platform263Modules)
                }
                bundledPlugin("Git4Idea")
            }

            task {
                useJUnit {
                    includeCategories("appland.WithoutAppMapAgent")
                }
            }
        }

        named("check") {
            dependsOn(testWithoutAgent.name)
        }

        withType<Test>().configureEach {
            // all our tests need the jar, even if the agent is disabled
            dependsOn(":downloadAppMapAgent")

            if (!project.hasProperty("includeNetworkTests")) {
                useJUnit {
                    excludeCategories("appland.RequiresNetwork")
                }
            }

            systemProperty("idea.test.execution.policy", "appland.AppLandTestExecutionPolicy")
            systemProperty("appland.testDataPath", rootProject.rootDir.resolve("src/test/data").path)
            if (isCI && githubToken != null) {
                systemProperty("appland.github_token", githubToken)
            }

            // to allow tests to access the custom Java 11 JDK
            systemProperties["NO_FS_ROOTS_ACCESS_CHECK"] = true

            // always execute tests, don't skip by Gradle's up-to-date checks in development
            outputs.upToDateWhen { false }

            // logging setup
            testLogging {
                setEvents(listOf(TestLogEvent.FAILED, TestLogEvent.STANDARD_OUT, TestLogEvent.STANDARD_ERROR))
            }

            testlogger {
                theme = ThemeType.PLAIN
            }
        }

        // only run the default test target with the AppMap agent
        named<Test>("test") {
            val logFileName = "appmap-agent-${System.currentTimeMillis()}.log"

            // attach AppMap agent, but only if Gradle is online
            jvmArgs(
                "-javaagent:$agentOutputPath",
                "-Dappmap.config.file=${rootProject.file("appmap.yml")}",
                "-Dappmap.debug.file=${project.layout.buildDirectory.asFile.get().resolve(logFileName)}",
                "-Dappmap.output.directory=${rootProject.file("tmp/appmap")}"
            )
            systemProperty("appmap.test.withAgent", "true")

            useJUnit {
                excludeCategories("appland.WithoutAppMapAgent")
            }
        }

        withType<Zip>().configureEach {
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        }
    }
}

project(":") {
    apply {
        plugin("org.jetbrains.intellij.platform")
    }

    dependencies {
        intellijPlatform {
            pluginComposedModule(implementation(project(":plugin-core")))
            pluginComposedModule(implementation(project(":plugin-gradle")))
            pluginComposedModule(implementation(project(":plugin-java")))
            pluginComposedModule(implementation(project(":plugin-maven")))
            pluginComposedModule(implementation(project(":plugin-copilot")))

            // adding this for runIde support
            compatiblePlugin("com.github.copilot")

            pluginVerifier()
            zipSigner()
        }
    }

    intellijPlatform {
        pluginConfiguration {
            version = pluginVersionString
            description.set(provider {
                file("${rootDir}/description.md").readText().renderMarkdown()
            })

            ideaVersion {
                sinceBuild.set(prop("sinceBuild"))
            }

            changeNotes.set(provider {
                val item = when {
                    pluginVersionString.matches(Regex("\\d+\\.\\d+\\.\\d+")) -> changelog.get(pluginVersionString)
                    else -> changelog.getLatest()
                }
                changelog.renderItem(item.withHeader(false), Changelog.OutputType.HTML)
            })
        }

        pluginVerification {
            ides {
                // Verify against the exact IDE builds used for compilation and tests, so the
                // verifier reuses the same cached IDEs instead of resolving "latest in range".
                // Versions come from gradle-<platform>.properties (single source of truth,
                // shared with the build platform) via ideVersionFor().
                create(IntelliJPlatformType.IntellijIdeaCommunity, ideVersionFor(251)) {
                    useInstaller = !isCI // earliest supported; match the build's IDE artifact (ZIP on CI)
                }
                create(IntelliJPlatformType.IntellijIdea, ideVersionFor(262)) {
                    useInstaller = !isCI // latest released; match the build's IDE artifact (ZIP on CI)
                }
            }

            failureLevel.set(
                listOf(
                    FailureLevel.INTERNAL_API_USAGES,
                    FailureLevel.COMPATIBILITY_PROBLEMS,
                    FailureLevel.OVERRIDE_ONLY_API_USAGES,
                    FailureLevel.NON_EXTENDABLE_API_USAGES,
                    FailureLevel.PLUGIN_STRUCTURE_WARNINGS,
                )
            )
        }

        publishing {
            token.set(System.getenv("JETBRAINS_MARKETPLACE_TOKEN"))
        }
    }


    changelog {
        path.set("${project.projectDir}/CHANGELOG.md")
    }

    tasks {
        buildPlugin {
            dependsOn(":copyPluginAssets")
            from(rootProject.layout.buildDirectory.dir("appmap-assets")) {
                into("")
                include("**/*")
            }
            // buildPlugin archives prepareSandbox's plugin directory, and that task stages the
            // webview source maps for local debugging (see below). They are ~25 MB and useless to
            // users, so drop them here: this is the only place the sandbox and the released
            // artifact can be told apart, because runIde and buildPlugin share prepareSandbox.
            exclude("**/webview/dist/*.map")
        }

        // Source maps make the minified webview bundle debuggable in JCEF devtools, which serves
        // <plugin>/webview/** over the IDE's built-in web server, so a map only has to exist next
        // to its bundle to be picked up. copyPluginAssets keeps them out of the staged assets, so
        // take them straight from the bundle output. Test sandboxes are skipped: nothing reads the
        // maps there, and it saves copying ~25 MB per sandbox on every test run.
        withType<PrepareSandboxTask>()
            .matching { !it.name.contains("Test", ignoreCase = true) }
            .configureEach {
                dependsOn(":bundleWebview")
                from(webviewDir.resolve("dist")) {
                    into("${rootProject.name}/webview/dist")
                    include("*.map")
                }
            }

        runIde {
            systemProperty("appmap.sandbox", "true")
            jvmArgs("-Xmx2048m", "-XX:+UnlockDiagnosticVMOptions")
        }

        @Suppress("unused")
        val runIdeWithDeploymentSettings by intellijPlatformTesting.runIde.registering {
            sandboxDirectory = project.layout.buildDirectory.dir("idea-sandbox-deployment-settings")

            prepareSandboxTask {
                doLast {
                    val settingsFile = pluginDirectory.file("site-config.json").get().asFile
                    if (!settingsFile.exists()) {
                        settingsFile.writeText(
                            """
                            {
                                "appMap.autoUpdateTools": false,
                                "appMap.telemetry": {
                                    "backend": "splunk"
                                }
                            }
                            """.trimIndent()
                        )
                    }
                }
            }

            task {
                systemProperty("appmap.sandbox", "true")
                jvmArgs("-Xmx2048m", "-XX:+UnlockDiagnosticVMOptions")
            }
        }

        // Runs the plugin as it ships -- compiled against the default platform -- on another IDE
        // build, an EAP say: `./gradlew runIdeOn`, or `-PrunIdeVersion=263.1234.5` for a build other
        // than the one in gradle-263.properties, and `-PrunIdeType=PY` for another product, PyCharm
        // here (the product codes are those of IntelliJPlatformType). The plugin is not recompiled
        // against the target IDE, so this is the local check which matches what users install: what moves between
        // platform versions shows in how the platform wires the plugin's class loader, and neither
        // the tests (they force the core class loader) nor the Plugin Verifier model that.
        // The property is deliberately not named `ideVersion`: that one selects the IDE the whole
        // build compiles against, see loadPlatformProperties.
        @Suppress("unused")
        val runIdeOn by intellijPlatformTesting.runIde.registering {
            type = providers.gradleProperty("runIdeType").map { IntelliJPlatformType.fromCode(it) }
                .orElse(IntelliJPlatformType.IntellijIdea)
            version = providers.gradleProperty("runIdeVersion").orElse(provider { ideVersionFor(263) })
            useInstaller = true // the multi-OS ZIP cannot launch on 2026+, see the dependency block
            sandboxDirectory = project.layout.buildDirectory.dir("idea-sandbox-run-ide-on")

            task {
                systemProperty("appmap.sandbox", "true")
                jvmArgs("-Xmx2048m", "-XX:+UnlockDiagnosticVMOptions")
            }
        }

        @Suppress("UNCHECKED_CAST")
        val downloadAppMapAgent by registering(Download::class) {
            src("https://api.github.com/repos/getappmap/appmap-java/releases/latest")
            dest(project.layout.buildDirectory.file("appmap-java.json"))
            overwrite(true)
            quiet(true)
            if (isCI && githubToken != null) {
                header("Authorization", "Bearer $githubToken")
            }

            doLast {
                val json = JsonSlurper().parseText(dest.readText()) as Map<*, *>
                val jarAsset = (json["assets"] as List<Map<*, *>>)
                    .filter { (it["name"] as? String)?.endsWith(".jar") == true }
                    .map { it["browser_download_url"]!! }
                    .firstOrNull()

                download.run {
                    src(jarAsset)
                    dest(agentOutputPath)
                    overwrite(false)
                    if (isCI && githubToken != null) {
                        header("Authorization", "Bearer $githubToken")
                    }
                }
            }
        }

        // appland-webview/dist is generated output and is not checked in, so the bundle is built
        // as part of any build that produces plugin resources. Both tasks drive the vendored Yarn
        // through Node directly instead of a `yarn` shim: there is nothing to install beyond Node,
        // and it behaves the same on the Windows CI runners.
        val yarnInstall by registering(Exec::class) {
            description = "Installs the webview's JavaScript dependencies."
            workingDir = webviewDir
            executable = "node"
            args(vendoredYarn.absolutePath, "install")
            // CI must resolve exactly what yarn.lock pins, and fail rather than silently drift.
            // Locally a plain install is friendlier: it lets a dependency bump update the lockfile
            // in place instead of failing until it is regenerated by hand.
            if (isCI) {
                args("--immutable")
            }

            inputs.files(
                webviewDir.resolve("package.json"),
                webviewDir.resolve("yarn.lock"),
                webviewDir.resolve(".yarnrc.yml"),
                vendoredYarn,
                yarnPatchesAndPlugins,
            ).withPropertyName("yarnConfiguration")
            // node_modules is ~215 MB over thousands of files, so snapshotting it as an output
            // costs more than the up-to-date check saves. Track Yarn's install state file instead,
            // plus an explicit check so a manually deleted node_modules still triggers a re-run.
            outputs.file(webviewDir.resolve(".yarn/install-state.gz")).withPropertyName("installState")
            outputs.upToDateWhen { webviewDir.resolve("node_modules").isDirectory }

            doFirst { requireNodeOnPath() }
        }

        val bundleWebview by registering(Exec::class) {
            description = "Bundles the webview JavaScript into appland-webview/dist."
            dependsOn(yarnInstall)
            workingDir = webviewDir
            executable = "node"
            args(vendoredYarn.absolutePath, "bundle")

            inputs.files(fileTree(webviewDir) {
                include("**/*.js", "**/*.ts", "**/*.html", "**/*.json")
                exclude("dist/**", "node_modules/**", ".yarn/**")
            }).withPropertyName("webviewSources")
            // tsup inlines every dependency into the bundle, so the output depends on the resolved
            // dependency set as much as on the sources. yarn.lock stands in for node_modules here,
            // for the same snapshotting reason -- at the cost of missing dependencies edited in
            // place. Patches are tracked alongside it because they change the installed code
            // without changing the lockfile.
            inputs.files(
                webviewDir.resolve("yarn.lock"),
                yarnPatchesAndPlugins,
            ).withPropertyName("resolvedDependencies")
            outputs.dir(webviewDir.resolve("dist")).withPropertyName("bundle")

            doFirst { requireNodeOnPath() }
        }

        val copyPluginAssets by registering(Copy::class) {
            dependsOn(downloadAppMapAgent, bundleWebview)
            doNotTrackState("target directory can contain temporary sockets")

            inputs.file("${project.rootDir}/NOTICE.txt")
            inputs.file(agentOutputPath)
            inputs.dir("${project.rootDir}/appland-webview")

            destinationDir = project.layout.buildDirectory.asFile.get()
            from(project.rootDir) {
                into("appmap-assets")
                include("NOTICE.txt")
            }
            from(agentOutputPath.parentFile) {
                into("appmap-assets/resources")
                include("*.jar")
            }
            from("${project.rootDir}/appland-webview") {
                into("appmap-assets/webview")
                include("*.html")
                include("dist/**")
                exclude("dist/*.map")
            }

            // Webview chunk filenames are content-hashed, and this task opts out of state tracking
            // (see above), so Gradle does no stale-output cleanup for it either. Without clearing
            // the target, every rebundle leaves the previous build's chunks behind and buildPlugin
            // ships them: unreferenced, but shipped. The directory is resolved here, at
            // configuration time, because reaching for it from the action would use Task.project
            // at execution time -- deprecated, and an error in Gradle 10.
            val staleWebviewBundle = project.layout.buildDirectory.dir("appmap-assets/webview/dist")
            doFirst {
                staleWebviewBundle.get().asFile.deleteRecursively()
            }
        }

        processResources {
            dependsOn(copyPluginAssets)
        }

        jar {
            dependsOn(copyPluginAssets)
        }

        patchPluginXml {
            dependsOn(copyPluginAssets)
        }
    }
}

project(":plugin-copilot") {
    dependencies {
        implementation(project(":plugin-core"))
        implementation("com.knuddels:jtokkit:1.1.0")

        // Unfortunately, we can't use the Copilot plugin in test mode. In test mode with version 1.5.30-231,
        // it throws an exception because the test service implementations are not included:
        //  java.lang.ClassNotFoundException: com.github.copilot.lang.agent.CopilotAgentProcessTestService
        /*intellijPlatform {
            compatiblePlugin("com.github.copilot")
        }*/
    }
}

project(":plugin-java") {
    dependencies {
        implementation(project(":plugin-core"))
        intellijPlatform {
            bundledPlugin("com.intellij.java")
            bundledPlugin("com.intellij.properties")
            // see javaTestCompanionPlugins
            if (platformVersion >= 262) {
                bundledPlugins(javaTestCompanionPlugins)
            }
        }
    }
}

project(":plugin-gradle") {
    dependencies {
        implementation(project(":plugin-core"))
        implementation(project(":plugin-java"))
        intellijPlatform {
            bundledPlugin("com.intellij.java")
            bundledPlugin("com.intellij.gradle")
            bundledPlugin("com.intellij.properties")
        }
    }
}

project(":plugin-maven") {
    dependencies {
        implementation(project(":plugin-core"))
        implementation(project(":plugin-java"))
        intellijPlatform {
            bundledPlugin("com.intellij.java")
            bundledPlugin("org.jetbrains.idea.maven")
            bundledPlugin("com.intellij.properties")
        }
    }
}

project(":tests-integration") {
    dependencies {
        implementation(project(":plugin-core"))
    }
}

// https://github.com/commonmark/commonmark-java
fun String.renderMarkdown(): String {
    val parser = Parser.builder().build()
    val document = parser.parse(this)
    val renderer = HtmlRenderer.builder().build()
    return renderer.render(document).trim()
}

// The build does not provision Node, so check for it up front: an absent binary otherwise surfaces
// as an opaque "A problem occurred starting process" failure from the Exec task.
fun requireNodeOnPath() {
    val found = System.getenv("PATH").orEmpty()
        .split(File.pathSeparator)
        .any { dir -> listOf("node", "node.exe").any { File(dir, it).canExecute() } }
    if (!found) {
        error(
            "Node.js was not found on PATH, but is required to build the AppMap webview bundle. " +
                "Install the version in .nvmrc and run the build again; see development.md."
        )
    }
}

fun prop(name: String): String {
    return extra.properties[name] as? String ?: error("Property `$name` is not defined in gradle.properties")
}

// Reads the `ideVersion` for a specific platform from its gradle-<platform>.properties file.
// This is the single source of truth shared between the build platform (loadPlatformProperties)
// and the plugin verifier, so the verifier reuses the exact same cached IDE builds.
fun ideVersionFor(platform: Int): String =
    loadProperties(rootDir.resolve("gradle-$platform.properties").toString())
        .getProperty("ideVersion")
        ?: error("`ideVersion` is not defined in gradle-$platform.properties")

fun loadPlatformProperties() {
    val platformVersion = prop("platformVersion").toInt()
    val platformFilePath = rootDir.resolve("gradle-$platformVersion.properties")
    loadProperties(platformFilePath.toString()).forEach { (key, value) ->
        val name = key.toString()
        // don't override properties which were overridden on the Gradle commandline with '-Pname=value"
        if (!rootProject.extra.has(name)) {
            rootProject.extra.set(name, value)
        }
    }
}
