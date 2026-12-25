# syntax=docker/dockerfile:1
# Builds the backend from source: `docker build .` needs nothing but Docker (deploy/deploy.sh does
# this on the VPS). jOOQ codegen needs a migrated Postgres; instead of Testcontainers (which would
# need the Docker socket) the build stage is Postgres 18 itself with the Temurin JDK copied in, and
# runs a throwaway server for the length of the Gradle run.
FROM postgres:18 AS build
COPY --from=eclipse-temurin:25-jdk /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk \
    PATH=/opt/java/openjdk/bin:$PATH \
    GRADLE_OPTS="-Dorg.gradle.daemon=false"
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY buildSrc buildSrc
COPY config config
COPY src src
RUN --mount=type=cache,target=/root/.gradle \
    install -d -o postgres /tmp/pg \
    && gosu postgres initdb -D /tmp/pg -U postgres --auth=trust >/dev/null \
    && gosu postgres pg_ctl -D /tmp/pg -o "-c listen_addresses=127.0.0.1 -p 5432" -w -l /tmp/pg.log start >/dev/null \
    && ./gradlew bootJar -PjooqJdbcUrl=jdbc:postgresql://127.0.0.1:5432/postgres \
    && gosu postgres pg_ctl -D /tmp/pg -m fast -w stop >/dev/null \
    && cp build/libs/lijstr-*.jar /app.jar

FROM eclipse-temurin:25-jre AS extract
WORKDIR /app
COPY --from=build /app.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:25-jre
# OS fixes land in Ubuntu before the base image is rebuilt; pebble (Canonical's service manager) is
# unused here and carries its own Go CVEs.
RUN apt-get update && apt-get upgrade -y --no-install-recommends && rm -rf /var/lib/apt/lists/* \
    && rm -f /usr/bin/pebble \
    && groupadd --system lijstr && useradd --system --gid lijstr --no-create-home lijstr
WORKDIR /app
COPY --from=extract /app/extracted/dependencies/ ./
COPY --from=extract /app/extracted/spring-boot-loader/ ./
COPY --from=extract /app/extracted/snapshot-dependencies/ ./
COPY --from=extract /app/extracted/application/ ./
USER lijstr
EXPOSE 8090 8091
# No curl or wget in the JRE image, bash's /dev/tcp does the job.
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=5 \
    CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8091 && printf "GET /actuator/health HTTP/1.0\r\n\r\n" >&3 && grep -q "\"status\":\"UP\"" <&3'
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "org.springframework.boot.loader.launch.JarLauncher"]
