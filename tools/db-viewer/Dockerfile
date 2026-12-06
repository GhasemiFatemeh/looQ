FROM eclipse-temurin:21-jre
WORKDIR /viewer
COPY DbViewer*.class ./
COPY ojdbc.jar ./
USER 10001
EXPOSE 8082
ENTRYPOINT ["java","-Xmx128m","-cp",".:ojdbc.jar","DbViewer"]
