plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":speech"))
    api(libs.okhttp)
    api("io.grpc:grpc-okhttp:1.70.0")
    api("io.grpc:grpc-stub:1.70.0")
    api("io.grpc:grpc-api:1.70.0")
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
}
