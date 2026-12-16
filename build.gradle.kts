import java.io.File
import java.net.URI
import java.util.zip.ZipFile

plugins {
    java
    id("org.springframework.boot") version "4.0.6"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.majstr"
version = "0.0.1-SNAPSHOT"
description = "Majstr backend — SaaS for Ukrainian contractors"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    // Actuator — exposes /actuator/health (DB indicator + liveness/readiness probes)
    // for external monitoring. Exposure is locked down to `health` in application.yml.
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    // Spring Boot 4 split Flyway auto-config into its own module; no starter pulls it.
    implementation("org.springframework.boot:spring-boot-flyway")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")

    implementation("io.jsonwebtoken:jjwt-api:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-impl:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-jackson:0.12.6")

    implementation("com.bucket4j:bucket4j_jdk17-core:8.14.0")

    // Web Push (VAPID / RFC 8291). MIT, github.com/web-push-libs/webpush-java.
    implementation("nl.martijndwars:web-push:5.1.2")
    // web-push declares Apache HttpClient and jose4j as `runtime` scope, but
    // PushService.send() returns org.apache.http.HttpResponse and declares
    // `throws org.jose4j.lang.JoseException` — both compile-time types where we
    // call it. Promote them onto the compile classpath; versions match what
    // web-push pulls transitively at runtime.
    implementation("org.apache.httpcomponents:httpcore:4.4.16")
    // 0.9.x, not the 0.7.9 web-push pulls: that build is from 2021 and carries
    // CVE-2023-31582. We call no jose4j API ourselves — it is on the compile classpath only
    // because PushService.send() declares JoseException — so the bump is low-risk for our
    // code; the class it needs (org.jose4j.lang.JoseException) is unchanged.
    implementation("org.bitbucket.b_c:jose4j:0.9.6")
    // web-push 5.1.2 ships BouncyCastle 1.71 (2022); pin to a newer build that
    // is tested on current JDKs so the security provider registers cleanly on
    // Java 21+. The provider classes used (EC key handling) are stable across
    // these versions, so this override is safe.
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")

    // Error monitoring. Core SDK only (no Spring Boot starter) — initialized
    // manually in SentryInitializer so it stays env-gated (blank SENTRY_DSN →
    // disabled, like Resend/VAPID) and avoids Spring Boot 4 auto-config surprises.
    implementation("io.sentry:sentry:8.43.1")

    // Object storage (Cloudflare R2 / any S3-compatible) — used when
    // app.storage.kind=s3. AWS SDK v2, sync client over the lightweight
    // URLConnection HTTP client (no Netty). BOM pins the module versions.
    implementation(platform("software.amazon.awssdk:bom:2.46.8"))
    implementation("software.amazon.awssdk:s3")
    implementation("software.amazon.awssdk:url-connection-client")

    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.8.6")

    // PDF generation. OpenPDF is LGPL fork of iText 4, actively maintained.
    implementation("com.github.librepdf:openpdf:2.0.3")

    // The NBU payment QR on the client portal (V217), rendered here as a PNG so a client can save it
    // to the gallery and scan it from his bank app. One small MIT class set, no dependencies.
    implementation("io.nayuki:qrcodegen:1.8.0")

    // Spreadsheet parsing for the "import my price list" flow (.xlsx via XSSF,
    // legacy .xls via HSSF). Deterministic parsing only — no AI. POI's log4j2-api
    // logging routes to logback via spring-boot-starter-logging's log4j-to-slf4j.
    // 5.4.1+: POI parses ATTACKER-SUPPLIED .xlsx/.xls here (any registered account can hit
    // the price-list and estimate import endpoints), so its OOXML-parsing fix from the 5.4.x
    // line (CVE-2025-31672) is not optional. 5.3.0 predates it.
    implementation("org.apache.poi:poi-ooxml:5.4.1")
    // Project-documentation import: text-layer extraction from design-project PDFs
    // (the accurate, cheap path — vision is only the fallback for scans/photos).
    implementation("org.apache.pdfbox:pdfbox:3.0.3")

    runtimeOnly("org.postgresql:postgresql")

    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")

    // DevTools: hot-reload of static resources + automatic restart on classpath changes.
    // developmentOnly so it never ships in a production jar.
    developmentOnly("org.springframework.boot:spring-boot-devtools")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.security:spring-security-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Integration slice against a REAL PostgreSQL (never H2 — the Flyway migrations are
    // PostgreSQL-specific). Until this existed, migrations, native queries, CHECK
    // constraints and the security URL matrix were never executed by any test: a bad
    // migration or a query typo shipped with the whole suite green and only failed at
    // prod startup or first request.
    //
    // `spring-boot-testcontainers` is what provides @ServiceConnection — Spring Boot 4
    // splits these per-feature modules out of the starters, so it must be declared.
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    // Testcontainers 2.x renamed EVERY module to a `testcontainers-` prefix
    // (`org.testcontainers:postgresql` → `…:testcontainers-postgresql`); the old
    // coordinates resolve to no version at all under Boot 4's BOM. The core module comes
    // in transitively. No `testcontainers-junit-jupiter`: that module only provides
    // @Testcontainers/@Container lifecycle, and the container here is a manually started
    // static singleton, so the annotation would be inert weight.
    testImplementation("org.testcontainers:testcontainers-postgresql")
}

tasks.withType<Test> {
    useJUnitPlatform()
    // Gradle forks the test JVM and does NOT pass its own system properties down, so
    // `-Dcontract.update=true` (RequestContractSnapshotTest, the PWA request contract)
    // would silently do nothing without this hand-off.
    systemProperty("contract.update", providers.systemProperty("contract.update").getOrElse("false"))
    // `-Dsamples.out=<dir>` (SamplePdfsIntegrationTest) writes the two sample PDFs for majstr.pro there.
    systemProperty("samples.out", providers.systemProperty("samples.out").getOrElse(""))
}

tasks.withType<JavaCompile> {
    options.compilerArgs.add("-parameters")
}

// A local run is dev unless told otherwise. A packaged jar has no such default and refuses to start
// without a known profile (ActiveProfileGuard).
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    environment("SPRING_PROFILES_ACTIVE", providers.environmentVariable("SPRING_PROFILES_ACTIVE").getOrElse("dev"))
}

// PDF generation needs Cyrillic-capable fonts. Bundled JDK fonts cannot do
// Ukrainian, and OpenPDF ships no fonts of its own. The DejaVu source repo
// holds only FontForge .sfd files; pre-built .ttf binaries live only in
// SourceForge release zips.
//
// The two TTFs are COMMITTED under src/main/resources/fonts/, so `onlyIf` below
// skips this task on every ordinary build. They used to be downloaded on each
// fresh checkout, which quietly put SourceForge on the critical path of BOTH the
// CI job and the Railway image build (the Dockerfile runs bootJar, and
// processResources depends on this task) — one `Connection reset` there failed
// the build with nothing wrong in the code, and a deploy could fail the same way.
//
// The task stays because it is how the fonts are fetched again after a version
// bump or a deletion. See README → PDF fonts.
val downloadPdfFonts by tasks.registering {
    description = "Fetch DejaVu fonts if missing (normally a no-op — they are committed)"
    group = "build setup"
    val fontDir = layout.projectDirectory.dir("src/main/resources/fonts")
    val zipUrl = "https://downloads.sourceforge.net/project/dejavu/dejavu/2.37/dejavu-fonts-ttf-2.37.zip"
    val needed = setOf("DejaVuSans.ttf", "DejaVuSans-Bold.ttf")
    outputs.files(needed.map { fontDir.file(it).asFile })
    onlyIf { needed.any { !fontDir.file(it).asFile.exists() } }
    doLast {
        val dir = fontDir.asFile
        dir.mkdirs()
        val temp = File.createTempFile("dejavu-", ".zip")
        try {
            logger.lifecycle("Downloading DejaVu fonts from $zipUrl")
            val connection = URI(zipUrl).toURL().openConnection() as java.net.HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "majstr-backend-gradle")
            connection.instanceFollowRedirects = true
            connection.inputStream.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            ZipFile(temp).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val basename = entry.name.substringAfterLast('/')
                    if (basename in needed) {
                        val target = File(dir, basename)
                        zip.getInputStream(entry).use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                        logger.lifecycle("Extracted $basename")
                    }
                }
            }
        } finally {
            temp.delete()
        }
    }
}

tasks.named("processResources") { dependsOn(downloadPdfFonts) }
