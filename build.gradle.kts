import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

apply(from = "secrets.gradle")

buildscript {
    repositories {
        google()

        mavenCentral()
        maven {
            url = uri("https://plugins.gradle.org/m2/")
        }
    }

    dependencies {
        classpath(libs.gradle)
        classpath(libs.googleServices)
        classpath(libs.firebaseCrashlyticsGradle)
        classpath(libs.kotlinGradlePlugin)
        classpath(libs.ktlintGradle)
        classpath(libs.gradleVersionsPlugin)
        classpath(libs.navigationSafeArgsGradlePlugin)
        classpath(libs.ossLicensesPlugin)
    }
}

allprojects {
    // C06-R7: explicit audited module/configuration dependency targets.
    val c06R7Module = project.file("gradle.lockfile").relativeTo(rootDir).invariantSeparatorsPath
    val c06R7Targets = rootProject.file("config/c06-r7-targets.tsv").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .map { it.split("\t") }
        .filter { it[0] == c06R7Module }
        .groupBy({ it[1] }, { it[2] to it[3] })
        .mapValues { (_, entries) -> entries.toMap() }
    configurations.configureEach {
        val targets = c06R7Targets[name].orEmpty()
        if (targets.isNotEmpty()) {
            resolutionStrategy.eachDependency {
                targets["${requested.group}:${requested.name}"]?.let {
                    useVersion(it)
                    because("C06-R7 audited application security candidate")
                }
            }
        }
    }

    // C06-R6: align audited host-tool configurations only.
    configurations.configureEach {
        val hostConfig = name
        resolutionStrategy.eachDependency {
            if (hostConfig in setOf("androidLintTool", "unified-test-platform-android-test-plugin-result-listener-gradle") &&
                requested.group == "org.apache.commons" && requested.name == "commons-lang3") {
                useVersion("3.18.0")
                because("C06-R6 scoped host-tool security candidate")
            }
            if (hostConfig in setOf("checkstyle") &&
                requested.group == "org.apache.commons" && requested.name == "commons-lang3") {
                useVersion("3.18.0")
                because("C06-R6 scoped host-tool security candidate")
            }
            if (hostConfig in setOf("androidLintTool", "unified-test-platform-android-test-plugin-result-listener-gradle") &&
                requested.group == "org.apache.httpcomponents" && requested.name == "httpclient") {
                useVersion("4.5.14")
                because("C06-R6 scoped host-tool security candidate")
            }
            if (hostConfig in setOf("checkstyle") &&
                requested.group == "org.codehaus.plexus" && requested.name == "plexus-utils") {
                useVersion("3.6.1")
                because("C06-R6 scoped host-tool security candidate")
            }
            if (hostConfig in setOf("ktlint") &&
                requested.group == "ch.qos.logback" && requested.name == "logback-core") {
                useVersion("1.5.34")
                because("C06-R6 scoped host-tool security candidate")
            }
            if (hostConfig in setOf("ktlint") &&
                requested.group == "ch.qos.logback" && requested.name == "logback-classic") {
                useVersion("1.5.34")
                because("C06-R6 scoped host-tool security candidate")
            }
            if (hostConfig in setOf("ktlint") &&
                requested.group == "org.slf4j" && requested.name == "slf4j-api") {
                useVersion("2.0.18")
                because("C06-R6 scoped host-tool security candidate")
            }
        }
    }

    // C06-R5: candidate alignment for UTP host tools only.
    configurations.configureEach {
        if (name in setOf("unified-test-platform-core",
                "unified-test-platform-android-test-plugin-host-emulator-control")) {
            resolutionStrategy.eachDependency {
                if (requested.group == "io.netty" &&
                    requested.name in setOf("netty-buffer", "netty-codec",
                        "netty-codec-http", "netty-codec-http2", "netty-codec-socks",
                        "netty-common", "netty-handler", "netty-handler-proxy",
                        "netty-resolver", "netty-transport",
                        "netty-transport-native-unix-common")) {
                    useVersion("4.1.137.Final")
                    because("C06-R5 UTP host-only security candidate")
                }
            }
        }
    }

    // C06-R3: align the vulnerable host/JVM-test BC family, not app classpaths.
    configurations.configureEach {
        val configName = name.lowercase(java.util.Locale.ROOT)
        if (configName.startsWith("unified-test-platform-") ||
            configName == "androidlinttool" ||
            configName.contains("unittest") ||
            configName in setOf("testcompileclasspath", "testruntimeclasspath")) {
            resolutionStrategy.eachDependency {
                if (requested.group == "org.bouncycastle" &&
                    requested.name in setOf("bcprov-jdk18on", "bcpkix-jdk18on", "bcutil-jdk18on")) {
                    useVersion("1.86")
                    because("C06-R3 scoped security candidate")
                }
            }
        }
    }

    // Resolve only configurations whose existing locks contain the affected family.
    tasks.register("resolveC06R3Locks") {
        doLast {
            val lock = project.file("gradle.lockfile")
            if (lock.isFile) {
                val targetConfigs = lock.readLines()
                    .filter { line ->
                        line.startsWith("org.bouncycastle:") &&
                            line.substringBefore("=").substringAfterLast(":") in setOf("1.79", "1.81") &&
                            line.substringBefore("=").substringAfter(":").substringBefore(":") in
                                setOf("bcprov-jdk18on", "bcpkix-jdk18on", "bcutil-jdk18on")
                    }
                    .flatMap { it.substringAfter("=").split(",") }
                    .filter {
                        val n = it.lowercase(java.util.Locale.ROOT)
                        n.startsWith("unified-test-platform-") || n == "androidlinttool" ||
                            n.contains("unittest") || n in setOf("testcompileclasspath", "testruntimeclasspath")
                    }.distinct().sorted()
                targetConfigs.forEach { configName ->
                    val config = configurations.getByName(configName)
                    check(config.isCanBeResolved) { "Non-resolvable configuration: $configName" }
                    val unresolved = config.incoming.resolutionResult.allDependencies
                        .filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
                    check(unresolved.isEmpty()) {
                        unresolved.joinToString("; ") { it.failure.message ?: it.requested.toString() }
                    }
                }
            }
        }
    }

    dependencyLocking {
        lockAllConfigurations()
        // Can't be locked, see https://github.com/gradle/gradle/issues/21396
        ignoredDependencies.add("org.jetbrains.kotlin:kotlin-stdlib-common")
    }

    // Regenerate every module's gradle.lockfile: ./gradlew resolveAndLockAll --write-locks
    tasks.register("resolveAndLockAll") {
        dependsOn(tasks.named("dependencies"))
    }

    repositories {
        maven {
            url = uri("$rootDir/.local-m2/")
            metadataSources {
                mavenPom()
                artifact() // Supports artifact only dependencies like those from medicmobile repo
            }
        }

        // Needs to go first to get specialty libraries https://stackoverflow.com/a/48438866/137744
        google()

        mavenLocal {
            content {
                includeModule("org.getodk", "javarosa")
            }
        }

        mavenCentral()

        maven { url = uri("https://central.sonatype.com/repository/maven-snapshots") }
        maven { url = uri("https://jitpack.io") }
        maven {
            url = uri("https://staging.dev.medicmobile.org/_couch/maven-repo")
            metadataSources { artifact() }
        }
    }

    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            freeCompilerArgs.set(listOf("-Xjvm-default=all"))
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}

apply(from = "config/dependency_updates.gradle")

tasks.register<GradleBuild>("checkCode") {
    tasks = listOf("pmd", "ktlintCheck", "checkstyle", "lintDebug")
}

// Create local Maven repo from cached Gradle dependencies
tasks.register<Sync>("cacheToMavenLocal") {
    from(File(gradle.gradleUserHomeDir, "caches/modules-2/files-2.1"))
    into("$rootDir/.local-m2")

    duplicatesStrategy = DuplicatesStrategy.INCLUDE

    // Convert from Gradle cache to Maven format
    eachFile {
        val parts = path.split("/")
        path = parts[0].replace(".", "/") +
            "/" + parts[1] +
            "/" + parts[2] +
            "/" + parts[4]
    }

    includeEmptyDirs = false
}

tasks.register<Exec>("testLab") {
    dependsOn("collect_app:assembleDebug", "collect_app:assembleDebugAndroidTest")

    executable = "gcloud"
    args = listOf(
        "beta", "firebase", "test", "android", "run",
        "--type", "instrumentation",
        "--num-uniform-shards=25",
        "--app", "collect_app/build/outputs/apk/debug/ODK-Collect-debug.apk",
        "--test", "collect_app/build/outputs/apk/androidTest/debug/ODK-Collect-debug-androidTest.apk",
        "--device", "model=MediumPhone.arm,version=34,locale=en,orientation=portrait",
        "--timeout", "15m",
        "--directories-to-pull", "/sdcard",
        "--test-targets", "notPackage org.odk.collect.android.regression",
        "--test-targets", "notPackage org.odk.collect.android.benchmark"
    )
}