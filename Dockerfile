# Expects the jar: run ./mvnw package first.
FROM eclipse-temurin:21-jre AS layers
WORKDIR /build
COPY target/kwestd.jar .
RUN java -Djarmode=tools -jar kwestd.jar extract --layers --destination out

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 kwestd
COPY --from=layers /build/out/dependencies/ ./
COPY --from=layers /build/out/application/ ./
USER kwestd
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "kwestd.jar"]
