// Mirror of build.gradle (Groovy DSL), kept in sync manually; the Groovy file is the applied one.
plugins {
    java
    id("org.springframework.boot")
}

dependencies {
    implementation(project(":otc-clear-core"))

    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.slf4j:slf4j-api")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName = "otc-clear-testdata.jar"
}

tasks.register<JavaExec>("generateSamples") {
    group = "documentation"
    description = "Regenerates the demo files under samples/"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "ac.tools.SampleWorkbookGenerator"
    args(rootProject.layout.projectDirectory.dir("samples").asFile.absolutePath)
}

tasks.register<JavaExec>("generatePositiveSamples") {
    group = "documentation"
    description = "Regenerates the generic sample files (all_positive.xlsx, positive_medium.csv)"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "ac.tools.PositiveSampleGenerator"
    args(rootProject.layout.projectDirectory.dir("samples").asFile.absolutePath)
}

tasks.register<JavaExec>("generateNegativeSamples") {
    group = "documentation"
    description = "Regenerates the negative sample files (negative_empty_cols.csv, negative_no_headers.csv, negative.xlsx)"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "ac.tools.NegativeSampleGenerator"
    args(rootProject.layout.projectDirectory.dir("samples").asFile.absolutePath)
}
