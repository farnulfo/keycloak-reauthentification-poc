FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /project
COPY pom.xml .
COPY src src
ARG BUILD_PROXY_HOST
ARG BUILD_PROXY_PORT=8080
RUN set --; \
    if [ -n "$BUILD_PROXY_HOST" ]; then \
      case "$BUILD_PROXY_PORT" in \
        ''|*[!0-9]*) echo 'BUILD_PROXY_PORT doit être un port numérique' >&2; exit 1 ;; \
      esac; \
      printf '%s\n' \
        '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0">' \
        '  <proxies><proxy>' \
        '    <id>docker-build</id><active>true</active><protocol>http</protocol>' \
        '    <host>${env.BUILD_PROXY_HOST}</host>' \
        "    <port>$BUILD_PROXY_PORT</port>" \
        '  </proxy></proxies>' \
        '</settings>' > /tmp/docker-settings.xml; \
      set -- --settings /tmp/docker-settings.xml; \
    fi; \
    mvn -B "$@" package -DskipTests
FROM eclipse-temurin:17.0.17_10-jre-jammy
WORKDIR /app
COPY --from=build /project/target/brokerage-1.0.0.jar app.jar
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "app.jar"]
