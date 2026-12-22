ARG JRE_IMAGE=docker.m.daocloud.io/library/eclipse-temurin:17-jre
FROM ${JRE_IMAGE}

WORKDIR /app
ARG JAR_FILE
COPY ${JAR_FILE} /app/app.jar

ENV JAVA_TOOL_OPTIONS="-Xms128m -Xmx320m -XX:MaxMetaspaceSize=128m"
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
