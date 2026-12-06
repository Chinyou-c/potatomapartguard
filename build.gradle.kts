plugins {
    java
    id("com.gradleup.shadow") version "9.0.0"
}

group = "world.potato"
version = "1.0.14"

repositories { mavenCentral() }

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

dependencies {
    compileOnly(files(providers.gradleProperty("foliaRuntime").get()))
    compileOnly(fileTree(providers.gradleProperty("foliaLibraries").get()) { include("**/*.jar") })
    implementation("org.xerial:sqlite-jdbc:3.45.3.0") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation(files(providers.gradleProperty("foliaRuntime").get()))
    testCompileOnly(fileTree(providers.gradleProperty("foliaLibraries").get()) { include("**/*.jar") })
    testRuntimeOnly(fileTree(providers.gradleProperty("foliaLibraries").get()) {
        include("**/*.jar")
        exclude("**/sqlite-jdbc/**", "**/slf4j-api/**")
    })
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
}

tasks.test { useJUnitPlatform() }
tasks.jar { enabled = false }
tasks.shadowJar {
    archiveClassifier.set("")
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
    from("LICENSE") {
        into("META-INF")
        rename { "LICENSE-PotatoMapArtGuard" }
    }
}
tasks.assemble { dependsOn(tasks.shadowJar) }

val smokeSupport = sourceSets.create("smokeSupport") {
    compileClasspath = sourceSets.main.get().compileClasspath
}
tasks.register<Jar>("smokeSupportJar") {
    archiveFileName.set("PMagSmokeSupport.jar")
    from(smokeSupport.output)
}
