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
    // Generates BuildConstants.java into the project's group package
    buildConstants {
        fields = mapOf(
            "VERSION" to project.version.toString(),
            "MC_VERSION" to mc,
            "PLUGIN_ID" to pluginId,
            "MAVEN_GROUP" to project.group.toString(),
        )
    }
    // ZenithProxy 26.3.0 requires Java 25; the plugin must match its class-file
    // level to compile against the proxy jar.
    javaReleaseVersion = JavaLanguageVersion.of(25)
    runTaskMixinLauncher = true
}

repositories {
    // 标准依赖走 Maven Central；2b2t 的 releases 仓库只放 ZenithProxy 自己的发布物，
    // 对 slf4j 之类的坐标会返回 404 HTML，被 Gradle 当成仓库错误后就再也不会问后面的仓库了。
    // 因此顺序是：Central → remote（第三方依赖镜像）→ releases（ZenithProxy）。
    mavenCentral()
    maven("https://maven.2b2t.vc/remote") { description = "Dependencies used by ZenithProxy" }
    maven("https://maven.2b2t.vc/releases") { description = "ZenithProxy Releases" }
}

dependencies {
    zenithProxy("com.zenith:ZenithProxy:$mc-SNAPSHOT")

    // 单元测试只覆盖不依赖 ZenithProxy 静态状态的协议客户端（YggdrasilClient）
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
