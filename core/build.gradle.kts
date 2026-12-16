plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.google.re2j:re2j:1.8")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
