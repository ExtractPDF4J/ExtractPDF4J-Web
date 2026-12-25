FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
RUN mvn -B -q -DskipTests package

FROM eclipse-temurin:21-jre-noble
RUN apt-get update && apt-get install -y --only-upgrade login passwd && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-eng tesseract-ocr-osd libgomp1 libglib2.0-0t64 fonts-dejavu-core ca-certificates && rm -rf /var/lib/apt/lists/* && useradd --create-home --uid 10001 app
WORKDIR /app
COPY --from=build --chown=app:app /build/target/app.jar /app/app.jar
USER app
ENV PORT=8080 JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=35 -Djava.awt.headless=true" OMP_THREAD_LIMIT=1
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/app.jar"]
