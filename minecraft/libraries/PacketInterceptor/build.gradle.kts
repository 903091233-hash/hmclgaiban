plugins {
    id("java")
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.ow2.asm:asm:9.8")
    implementation("org.ow2.asm:asm-commons:9.8")
}

tasks.register<Jar>("agentJar") {
    archiveFileName.set("packet-interceptor.jar")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))

    from(sourceSets.main.get().output)

    manifest {
        attributes(
            "Premain-Class" to "org.jackhuang.hmcl.agent.AgentMain",
            "Agent-Class" to "org.jackhuang.hmcl.agent.AgentMain",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true"
        )
    }

    // Include ASM in the JAR
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
}
