/*
 * Copyright 2026 Atos Secure Digital GmbH
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License, version 3,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

import java.util.Base64

fun decodeNexusPassword(password: String?): String? {
    if (password == null || !password.startsWith("enc:")) {
        return password
    }
    return try {
        String(Base64.getDecoder().decode(password.removePrefix("enc:")), Charsets.UTF_8)
    } catch (e: IllegalArgumentException) {
        throw GradleException("NEXUS_PASSWORD has an 'enc:' prefix but is not valid Base64.", e)
    }
}

/**
 * Verifies the open-source conventions of every SDK module:
 *  - all sources live below the package `solutions.dirx.identity.connector.sdk`,
 *  - every source file carries the AGPL-3.0-only license header,
 *  - no source imports DirX Identity internal packages (only the SDK's own packages),
 *  - no runtime dependency comes from DirX Identity internal groups (only SDK modules).
 */
abstract class VerifySdkConventions : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val runtimeComponents: ListProperty<String>

    @get:Input
    @get:Optional
    abstract val forbidAllRuntimeDependencies: Property<Boolean>

    @get:OutputFile
    abstract val report: RegularFileProperty

    private val requiredPackage = "solutions.dirx.identity.connector.sdk"
    private val packageRegex = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""")
    private val forbiddenImport = Regex(
        """(?m)^\s*import\s+(static\s+)?(siemens|com\.siemens|net\.atos|org\.exolab|solutions\.dirx\.identity(?!\.connector\.sdk\.))\."""
    )
    private val sdkArtifactPrefix = "solutions.dirx.identity:dirx-dxi-connector-sdk-"
    private val forbiddenGroups = listOf(
        "solutions.dirx.identity", "com.siemens", "siemens", "net.atos", "org.codehaus.castor", "castor"
    )

    @TaskAction
    fun verify() {
        val violations = mutableListOf<String>()
        sources.asFileTree.matching { include("**/*.java") }.forEach { f ->
            val text = f.readText()
            val head = text.lineSequence().take(20).joinToString("\n")
            if (!head.contains("SPDX-License-Identifier: AGPL-3.0-only")) {
                violations += "${f.name}: missing AGPL-3.0-only license header"
            }
            if (f.name != "module-info.java") {
                val pkg = packageRegex.find(text)?.groupValues?.get(1)
                if (pkg == null || !(pkg == requiredPackage || pkg.startsWith("$requiredPackage."))) {
                    violations += "${f.name}: package '$pkg' is not below '$requiredPackage'"
                }
            }
            forbiddenImport.findAll(text).forEach { m ->
                violations += "${f.name}: forbidden import '${m.value.trim()}'"
            }
        }
        val components = runtimeComponents.get()
        if (forbidAllRuntimeDependencies.getOrElse(false)) {
            components.forEach { id ->
                violations += "api module must not have runtime dependency '$id'"
            }
        }
        components.forEach { id ->
            val internal = forbiddenGroups.any { id.startsWith("$it.") || id.startsWith("$it:") }
            if (internal && !id.startsWith(sdkArtifactPrefix)) {
                violations += "forbidden runtime dependency '$id'"
            }
        }
        report.get().asFile.writeText(violations.joinToString("\n"))
        if (violations.isNotEmpty()) {
            throw GradleException("SDK convention violations:\n  " + violations.joinToString("\n  "))
        }
    }
}

val sdkLibs = libs

val javaModules = subprojects.filter { it.name != "dirx-dxi-connector-sdk-bom" }

subprojects {
    group = rootProject.group
    version = rootProject.version

    apply(plugin = "maven-publish")
    apply(plugin = "signing")

    extensions.configure<PublishingExtension> {
        repositories {
            // Local staging repository, used to verify consumption by Maven/Gradle builds.
            maven {
                name = "staging"
                url = uri(rootProject.layout.buildDirectory.dir("staging-repo"))
            }
            maven {
                name = "nexusHosted"
                url = uri("https://nexus.gsissc.myatos.net/repository/GH_DE_MUC_CYSP_DIRX_MAVEN2_RHR/")
                credentials {
                    username = System.getenv("NEXUS_USERNAME")
                    password = decodeNexusPassword(System.getenv("NEXUS_PASSWORD"))
                }
            }
            val publishUrl = System.getenv("SDK_PUBLISH_URL")
            if (!publishUrl.isNullOrEmpty()) {
                maven {
                    name = "release"
                    url = uri(publishUrl)
                    credentials {
                        username = System.getenv("SDK_PUBLISH_USERNAME")
                        password = System.getenv("SDK_PUBLISH_PASSWORD")
                    }
                }
            }
        }
        publications.withType<MavenPublication>().configureEach {
            pom {
                url.set(providers.gradleProperty("sdkProjectUrl"))
                licenses {
                    license {
                        name.set("GNU Affero General Public License, version 3 only")
                        url.set("https://www.gnu.org/licenses/agpl-3.0.html")
                        distribution.set("repo")
                    }
                }
                organization {
                    name.set("Atos Secure Digital GmbH")
                }
                developers {
                    developer {
                        name.set("DirX Identity Team")
                        organization.set("Atos Secure Digital GmbH")
                    }
                }
                scm {
                    url.set(providers.gradleProperty("sdkProjectUrl"))
                }
            }
        }
    }

    // Artifacts are signed (required by Maven Central) when an ASCII-armored PGP key is provided.
    val signingKey = System.getenv("SDK_SIGNING_KEY")
    if (!signingKey.isNullOrEmpty()) {
        extensions.configure<SigningExtension> {
            useInMemoryPgpKeys(signingKey, System.getenv("SDK_SIGNING_PASSWORD"))
            sign(extensions.getByType<PublishingExtension>().publications)
        }
    }
}

configure(javaModules) {
    apply(plugin = "java-library")

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
        withSourcesJar()
        withJavadocJar()
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(21)
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Xlint:-processing", "-Werror"))
    }

    tasks.withType<Javadoc>().configureEach {
        (options as StandardJavadocDocletOptions).apply {
            encoding = "UTF-8"
            addStringOption("Xdoclint:all,-missing", "-quiet")
            links("https://docs.oracle.com/en/java/javase/21/docs/api/")
        }
    }

    tasks.withType<Jar>().configureEach {
        manifest {
            attributes(
                "Automatic-Module-Name" to project.name.removePrefix("dirx-dxi-").replace('-', '.')
                    .let { "solutions.dirx.identity.$it" },
                "Implementation-Title" to project.name,
                "Implementation-Version" to project.version,
                "Implementation-Vendor" to "Atos Secure Digital GmbH"
            )
        }
        from(rootProject.files("LICENSE", "NOTICE")) { into("META-INF") }
    }

    dependencies {
        "compileOnlyApi"(sdkLibs.jspecify)
        "testImplementation"(platform(sdkLibs.junit.bom))
        "testImplementation"(sdkLibs.junit.jupiter)
        "testRuntimeOnly"(sdkLibs.junit.platform.launcher)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    // Samples are source examples only and are not published.
    if (!project.name.contains("-sample-")) extensions.configure<PublishingExtension> {
        publications {
            create<MavenPublication>("maven") {
                from(components["java"])
                pom {
                    name.set(project.name)
                    description.set(project.description ?: project.name)
                }
            }
        }
    }

    val verifySdkConventions = tasks.register<VerifySdkConventions>("verifySdkConventions") {
        group = "verification"
        description = "Verifies package, license header and dependency conventions of the SDK."
        val sourceSets = project.extensions.getByType<SourceSetContainer>()
        sources.from(sourceSets.map { it.allJava.sourceDirectories })
        runtimeComponents.set(configurations.named("runtimeClasspath").map { cfg ->
            val result = cfg.incoming.resolutionResult
            result.allComponents.filter { it != result.root }.map { it.id.displayName }
        })
        forbidAllRuntimeDependencies.set(project.name == "dirx-dxi-connector-sdk-api")
        report.set(layout.buildDirectory.file("reports/sdk-conventions.txt"))
    }
    tasks.named("check") { dependsOn(verifySdkConventions) }
}

// Deployable bundles of the generic connectors, so that they can be used without own code
// (see docs/configuration-guide.md): build/connector/<name>-<version>-connector.zip with a
// directory <name>/ that contains the connector jar and its runtime dependencies. The SDK API
// is provided by DirX Identity and is not bundled. The jdbc and spml modules are also libraries
// for other connectors and register no connector themselves; their bundles add a registration jar
// (not published) with the service registration of the generic connector.
val libraryConnectors = setOf("jdbc", "spml")
mapOf(
    "scim" to "dirx-dxi-connector-sdk-scim",
    "jdbc" to "dirx-dxi-connector-sdk-jdbc",
    "spml" to "dirx-dxi-connector-sdk-spml",
).forEach { (name, module) ->
    project(":$module") {
        val registrationJar = if (name in libraryConnectors) {
            tasks.register<Jar>("registrationJar") {
                group = "distribution"
                description = "Assembles the jar that registers the generic '$name' connector in its bundle."
                archiveFileName.set("$module-registration-${project.version}.jar")
                destinationDirectory.set(layout.buildDirectory.dir("registration"))
                from(file("src/registration"))
                // not a module: the library jar already carries the module name
                doFirst { manifest.attributes.remove("Automatic-Module-Name") }
            }
        } else {
            null
        }
        val connectorBundle = tasks.register<Zip>("connectorBundle") {
            group = "distribution"
            description = "Assembles the deployable bundle of the generic '$name' connector."
            archiveFileName.set("$name-${project.version}-connector.zip")
            destinationDirectory.set(layout.buildDirectory.dir("connector"))
            into(name) {
                from(rootProject.files("LICENSE", "NOTICE"))
                from(tasks.named("jar"))
                if (registrationJar != null) {
                    from(registrationJar)
                }
                from(configurations.named("runtimeClasspath").map { cfg ->
                    cfg.filter { !it.name.startsWith("dirx-dxi-connector-sdk-api-") }
                })
            }
        }
        tasks.named("assemble") { dependsOn(connectorBundle) }
    }
}

// Builds the connector template (template/) against the SDK modules of this build,
// published to the local staging repository. Verifies that the template, i.e. a
// consumer outside this build, can resolve and use the published artifacts.
tasks.register<GradleBuild>("verifyTemplate") {
    group = "verification"
    description = "Builds and tests the connector template against the staged SDK artifacts."
    dependsOn(subprojects.mapNotNull { p ->
        if (p.name.contains("-sample-")) null else "${p.path}:publishAllPublicationsToStagingRepository"
    })
    dir = file("template")
    tasks = listOf("clean", "build")
    startParameter.projectProperties = mapOf(
        "connectorSdkRepository" to layout.buildDirectory.dir("staging-repo").get().asFile.toURI().toString(),
        "connectorSdkVersion" to project.version.toString(),
    )
}
