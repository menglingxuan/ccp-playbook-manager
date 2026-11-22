// Mirror of build.gradle (Groovy DSL), kept in sync manually.
// Gradle evaluates the Groovy script when both files are present, so this file documents the same
// configuration but is not applied; any change must be applied to both.
plugins {
    id("org.springframework.boot") version "4.2.0" apply false
}

allprojects {
    group = "ac"
    version = "0.1.0"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java-library")

    configure<JavaPluginExtension> {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }

    dependencies {
        "implementation"(platform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
        "annotationProcessor"(platform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
        "compileOnly"("org.projectlombok:lombok")
        "annotationProcessor"("org.projectlombok:lombok")
        "testCompileOnly"(platform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
        "testAnnotationProcessor"(platform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
        "testCompileOnly"("org.projectlombok:lombok")
        "testAnnotationProcessor"("org.projectlombok:lombok")
        "testImplementation"("org.springframework.boot:spring-boot-starter-test")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.add("-parameters")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        systemProperty("file.encoding", "UTF-8")
    }
}
