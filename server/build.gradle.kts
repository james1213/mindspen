plugins {
    java
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "app.mindspen"
version = "0.11.0"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    // Argon2id do haseł
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    // PostgreSQL uruchamiany w testach bez Dockera
    testImplementation("io.zonky.test:embedded-postgres:2.2.3")
    testImplementation(enforcedPlatform("io.zonky.test.postgres:embedded-postgres-binaries-bom:18.7.0"))
    // Sprawdzanie odpowiedzi HTTP w testach względem api/openapi.yaml
    testImplementation("com.atlassian.oai:openapi-request-validator-core:3.0.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Stała nazwa pliku — łatwiej w Dockerfile
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName = "app.jar"
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-parameters")
}

tasks.test {
    useJUnitPlatform()
    // Wspólne przypadki testowe z kontraktu API (-PfixturesDir=... pozwala podać inny katalog)
    val fixturesDir = (findProperty("fixturesDir") as String?) ?: file("../api/fixtures").absolutePath
    systemProperty("fixtures.dir", fixturesDir)
    inputs.dir(fixturesDir)
    systemProperty("openapi.spec", file("../api/openapi.yaml").absolutePath)
    inputs.file("../api/openapi.yaml")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// `./gradlew bootTestRun` — serwer deweloperski z wbudowanym PostgreSQL (bez Dockera)
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootTestRun") {
    mainClass = "app.mindspen.server.DevServer"
    workingDir = projectDir
}
