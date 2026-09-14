FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml ./
RUN mvn -q dependency:go-offline
COPY src src
RUN mvn -q clean package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S alodra && adduser -S alodra -G alodra
COPY --from=build /app/target/*.jar app.jar
USER alodra
EXPOSE 8080
# Uses wget (present in the alpine JRE base image) rather than curl, which isn't
# installed here — this is the same endpoint SecurityConfig permits unauthenticated
# and spring-boot-starter-actuator now actually provides (see pom.xml/application.yml).
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=5 \
    CMD wget -q -O /dev/null http://127.0.0.1:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-jar", "app.jar"]
