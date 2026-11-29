plugins {
    id("zenithproxy.plugin.dev") version "1.2.+"
}

group = property("maven_group") as String
version = property("plugin_version") as String
val mc = property("mc") as String
val pluginId = property("plugin_id") as String

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

// 共享源码在构建时编译进本插件 jar（见 ../../shared/README.md）。
// 修改 shared/ 后必须重建所有插件：../../scripts/build-all.sh
sourceSets {
    main { java.srcDir(file("../../shared/src/main/java")) }
    test { java.srcDir(file("../../shared/src/test/java")) }
}

zenithProxyPlugin {
    buildConstants {
        fields = mapOf(
            "VERSION" to project.version.toString(),
            "MC_VERSION" to mc,
            "PLUGIN_ID" to pluginId,
            "MAVEN_GROUP" to project.group.toString(),
        )
    }
    javaReleaseVersion = JavaLanguageVersion.of(25)
    runTaskMixinLauncher = true
}

repositories {
    mavenCentral()
    maven("https://maven.2b2t.vc/remote") { description = "Dependencies used by ZenithProxy" }
    maven("https://maven.2b2t.vc/releases") { description = "ZenithProxy Releases" }
}

dependencies {
    zenithProxy("com.zenith:ZenithProxy:$mc-SNAPSHOT")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
