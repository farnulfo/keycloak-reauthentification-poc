FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /project
COPY pom.xml .
COPY src src
RUN mvn -B package -DskipTests
FROM eclipse-temurin:17.0.17_10-jre-jammy
WORKDIR /app
COPY --from=build /project/target/brokerage-1.0.0.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]
