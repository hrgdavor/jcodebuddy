plugins {
    java
    alias(libs.plugins.intelliJPlatform)
}

group = "hr.hrg.jetbrains.jcodebuddy"
version = providers.gradleProperty("version").get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
    // jcodebuddy-compile, jcodebuddy-watch and jcodebuddy-ipc are this repository's Maven modules. Install
    // them first:
    //   mvn -o -pl :jcodebuddy-compile,:jcodebuddy-watch,:jcodebuddy-ipc install -DskipTests
    mavenLocal()
    intellijPlatform {
        defaultRepositories()
    }
}

// The ECJ the plugin bundles. The transitive one comes from jcodebuddy-compile's POM, which pins the upstream
// release; the patched compiler is a distinct artifact version (see jcodebuddy/ecj-patches/), so it is selected the
// same way any other dependency version is:
//
//   ./gradlew buildPlugin                            → upstream ECJ
//   ./gradlew buildPlugin -PcustomEcj                → 3.46.100-jcb1
//   ./gradlew buildPlugin -PecjVersion=3.46.100-jcb1 → an explicit version
val ecjVersion = providers.gradleProperty("ecjVersion")
    .orElse(if (providers.gradleProperty("customEcj").isPresent) "3.46.100-jcb1" else "3.46.100")

configurations.configureEach {
    resolutionStrategy.force("org.eclipse.jdt:ecj:${ecjVersion.get()}")
}

dependencies {
    // These are implementation dependencies, not compileOnly: the plugin must bundle the compiler, its ECJ
    // dependency, the fs-meta client and the live-tool socket into the distributable.
    implementation("hr.hrg.jcodebuddy:jcodebuddy-compile:1.0-SNAPSHOT")
    implementation("org.eclipse.jdt:ecj:${ecjVersion.get()}")
    // The repository's one content hash: WyHash, never SHA-256 (AGENTS.md § 2). Used by the
    // incremental hash store and the clean-rebuild byte comparison.
    implementation("hr.hrg:wyhash:1.2.0")
    implementation("hr.hrg.jcodebuddy:jcodebuddy-watch:1.0-SNAPSHOT")
    implementation("hr.hrg.jcodebuddy:jcodebuddy-ipc:1.0-SNAPSHOT")

    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        testFramework(org.jetbrains.intellij.platform.gradle.TestFrameworkType.Platform)
    }

    testImplementation(libs.junit)
}

intellijPlatform {
    pluginConfiguration {
        id = "hr.hrg.jetbrains.jcodebuddy.incremental"
        name = "JCodeBuddy Incremental Build"
        version = providers.gradleProperty("version")
        vendor {
            name = "Davor Hrg"
            url = "https://github.com/hrgdavor"
        }
        description = providers.provider {
            "Replaces IntelliJ's Java auto-build with an fs-meta-driven ECJ incremental compiler. " +
                    "Compiler diagnostics are published directly to the editor; no JSON hand-off is used."
        }
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
        }
    }

    pluginVerification {
        ides {
            recommended()
        }
    }
}

tasks {
    wrapper {
        gradleVersion = providers.gradleProperty("gradleVersion").get()
    }
}
