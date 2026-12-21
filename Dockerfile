# --- Étape 1 : compilation et tests ---
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package

# --- Étape 2 : image d'exécution minimale, utilisateur non-root ---
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home sqlpilot
COPY --from=build /src/target/sqlpilot.jar /app/sqlpilot.jar
USER sqlpilot
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "/app/sqlpilot.jar"]
CMD ["http"]
