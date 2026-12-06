FROM eclipse-temurin:21-jre
WORKDIR /app
COPY app.jar app.jar
USER 10001
EXPOSE 8081
ENTRYPOINT ["java","-jar","app.jar"]
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=8 CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8081; printf "GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3; IFS= read -r line <&3; [[ "$line" == *"200"* ]]'
