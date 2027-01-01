import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { alias(libs.plugins.kotlin.jvm) }

// Game rules and vision logic. Plain Kotlin with no Android in it, so all of it can be tested on a computer.
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
    api(libs.json)
    testImplementation(kotlin("test"))
}

// The tests run the same C code as the phone, compiled for this computer. It needs clang.
val hostLib = tasks.register<Exec>("hostLib") {
    val out = layout.buildDirectory.file("native/libopendarts.so").get().asFile
    val home = System.getProperty("java.home")
    inputs.dir("native")
    outputs.file(out)
    doFirst { out.parentFile.mkdirs() }
    commandLine("clang", "-O3", "-march=native", "-ffp-contract=fast", "-shared", "-fPIC", "-I$home/include", "-I$home/include/linux", "-I$home/include/darwin", "-o", out.path, "native/nn.c", "native/jni.c", "native/pool.c", "-lm", "-lpthread")
}

tasks.test {
    useJUnitPlatform()
    dependsOn(hostLib)
    systemProperty("java.library.path", layout.buildDirectory.dir("native").get().asFile.path)
    systemProperty("shared", rootDir.parentFile.path)
    inputs.dir(rootDir.parentFile.resolve("app/test/fixtures")).optional()
    inputs.dir(rootDir.parentFile.resolve("app/public/models")).optional()
}
