FROM eclipse-temurin:21-jre
COPY package/ /opt/ords/
ENV PATH="/opt/ords/bin:${PATH}"
ENV JAVA_TOOL_OPTIONS="-Xmx512m"
WORKDIR /config
USER 10001
EXPOSE 8080
ENTRYPOINT ["/opt/ords/bin/ords"]
