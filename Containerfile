# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /app
# The REST example consumes com.dbsealedsets:keyvaultdb from the local Maven
# repository (Quarkus resolves the extension as a jar during code generation),
# so install the library modules before building the application.
COPY lib ./lib
RUN mvn -q -B -f lib/pom.xml install -DskipTests
WORKDIR /app/examples/key-vault-db-rest
COPY examples/key-vault-db-rest/pom.xml .
RUN mvn -q dependency:go-offline
COPY examples/key-vault-db-rest/src ./src
# Image builds never run tests, so there is no jacoco.exec to analyse: skip
# JaCoCo explicitly instead of relying on its "missing data file" skip.
# Test-only dev key generation (maven-antrun-plugin) is skipped as well, so the
# builder image does not need openssl and no key material is ever created here.
RUN mvn -q package -Dmaven.test.skip=true -Djacoco.skip=true -Dmaven.antrun.skip=true

FROM eclipse-temurin:17-jre
# Run as an unprivileged, fixed numeric user (matches k8s securityContext).
RUN groupadd -g 10001 app && useradd -u 10001 -g 10001 -M app
WORKDIR /app
COPY --from=build /app/examples/key-vault-db-rest/target/quarkus-app /app/quarkus-app
EXPOSE 8080
# No extra packages required: probe over bash's /dev/tcp.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /q/health/live HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3 && grep -q 'HTTP/1.1 200' <&3"]
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/quarkus-app/quarkus-run.jar"]
