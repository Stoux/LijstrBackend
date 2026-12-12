# Packages a jar built outside Docker: run `./gradlew bootJar` first. The build itself needs Docker
# (jOOQ codegen and tests use Testcontainers), so it can't run inside `docker build`.
FROM eclipse-temurin:25-jre AS extract
WORKDIR /app
COPY build/libs/lijstr-*.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:25-jre
RUN groupadd --system lijstr && useradd --system --gid lijstr --no-create-home lijstr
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
