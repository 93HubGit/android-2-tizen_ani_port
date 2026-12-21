plugins { java }

repositories {
    google()
    // Central rate limits hosted builds; mirror only the pinned build and test dependencies.
    maven("https://maven-central.storage-download.googleapis.com/maven2/") {
        content {
            includeVersion("org.ow2.asm", "asm", "9.8")
            includeVersion("org.ow2", "ow2", "1.5.1")
            includeVersion("junit", "junit", "4.13.2")
            includeVersion("org.hamcrest", "hamcrest-core", "1.3")
            includeVersion("org.hamcrest", "hamcrest-parent", "1.3")
        }
    }
    mavenCentral()
}

dependencies {
    implementation("org.ow2.asm:asm:9.8")
    testImplementation("junit:junit:4.13.2")
}

java { toolchain.languageVersion.set(JavaLanguageVersion.of(17)) }
