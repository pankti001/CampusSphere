# The online server (Render, free). Build: compile, then unpack the program so it starts faster. Run: only Java and the program.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw && ./mvnw -q -B dependency:go-offline
COPY src/main src/main
RUN ./mvnw -q -B package -DskipTests && cp target/*.jar app.jar && java -Djarmode=tools -jar app.jar extract --destination /app

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app ./
# The AI link needs this part of Java; stop here rather than put a server online without it.
RUN java --list-modules | grep -q "^jdk.httpserver"
# A practice start (no database, no network) remembers the loaded classes, so real starts are quicker on a small host.
RUN DB_URL=jdbc:postgresql://127.0.0.1:1/none DB_USERNAME=none DB_PASSWORD=none JWT_SECRET=cHJhY3RpY2Utc3RhcnQtb25seS1ub3QtYS1yZWFsLXNlY3JldC0wMDAwMDAwMDAw \
    java -XX:ArchiveClassesAtExit=app.jsa -Xmx300m -XX:+UseSerialGC -Dspring.context.exit=onRefresh -Dspring.profiles.active=online \
      -Dspring.datasource.hikari.initialization-fail-timeout=-1 -Dspring.jpa.hibernate.ddl-auto=none \
      -Dspring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect \
      -Dspring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access=false -jar app.jar || echo "No start archive; the server starts normally"
RUN useradd --system --no-create-home campussphere
USER campussphere
ENV SPRING_PROFILES_ACTIVE=online
# Indian time, as on the laptop; the host itself runs on UTC.
CMD ["java", "-Duser.timezone=Asia/Kolkata", "-XX:SharedArchiveFile=app.jsa", "-Xshare:auto", "-Xmx300m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-jar", "app.jar"]
