import org.gradle.api.artifacts.VersionCatalogsExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("jskat.kotlin-library-conventions")

    alias(libs.plugins.javafx)
}

dependencies {
    implementation(project(":jskat-base"))
    implementation(libs.jackson.databind)
}

val javafxVersion = extensions.getByType<VersionCatalogsExtension>()
    .named("libs")
    .findVersion("javafx")
    .get()
    .requiredVersion

javafx {
    modules = listOf("javafx.base", "javafx.fxml", "javafx.web")
    version = javafxVersion
}

val javaClassesDirectory = tasks.named<JavaCompile>("compileJava").flatMap { it.destinationDirectory }
val kotlinClassesDirectory = tasks.named<KotlinCompile>("compileKotlin").flatMap { it.destinationDirectory }

tasks.named<Jar>("jar") {
    duplicatesStrategy = DuplicatesStrategy.FAIL

    eachFile {
        // IntelliJ can write Kotlin classes and module metadata into the Java output directory.
        if (file == javaClassesDirectory.get().file(path).asFile &&
            kotlinClassesDirectory.get().file(path).asFile.isFile
        ) {
            exclude()
        }
    }
}
