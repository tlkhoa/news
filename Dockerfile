FROM eclipse-temurin:11-jdk

# Install curl
RUN apt-get update && \
    apt-get install -y --no-install-recommends curl && \
    rm -rf /var/lib/apt/lists/*

VOLUME /tmp
EXPOSE 80
ADD target/news-0.0.1-SNAPSHOT.jar news-0.0.1-SNAPSHOT.jar
ENTRYPOINT ["java","-jar","/news-0.0.1-SNAPSHOT.jar"]