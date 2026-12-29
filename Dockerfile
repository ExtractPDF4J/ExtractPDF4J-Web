FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
RUN apt-get update && apt-get install -y --no-install-recommends git && rm -rf /var/lib/apt/lists/*
COPY pom.xml core-revision.txt ./
COPY .mvn/central-settings.xml .mvn/central-settings.xml
RUN set -eu; revision="$(cat core-revision.txt)"; \
    git init pinned-core; git -C pinned-core remote add origin https://github.com/ExtractPDF4J/ExtractPDF4J.git; \
    git -C pinned-core fetch --depth 1 origin "$revision"; git -C pinned-core checkout --detach FETCH_HEAD; \
    test "$(git -C pinned-core rev-parse HEAD)" = "$revision"; \
    mvn -B -s .mvn/central-settings.xml -f pinned-core/pom.xml -pl extractpdf4j-core -am install -DskipTests -Dmaven.javadoc.skip=true -Dmaven.source.skip=true
COPY src src
RUN mvn -B -s .mvn/central-settings.xml -DskipTests package

FROM eclipse-temurin:21-jre-noble
RUN apt-get update && apt-get install -y --only-upgrade login passwd && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-eng tesseract-ocr-osd libgomp1 libglib2.0-0t64 fonts-dejavu-core ca-certificates && rm -rf /var/lib/apt/lists/* && useradd --create-home --uid 10001 app
WORKDIR /app
COPY --from=build --chown=app:app /build/target/app.jar /app/app.jar
USER app
ENV PORT=8080 JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=35 -Djava.awt.headless=true" OMP_THREAD_LIMIT=1
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/app.jar"]
