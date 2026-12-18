FROM eclipse-temurin:17.0.21.1_2-jre-jammy
VOLUME /tmp
COPY /target/app.jar /app.jar
EXPOSE 8080
ENTRYPOINT ["java","-Djava.security.egd=file:/dev/./urandom", "-Dspring.profiles.active=prod","-jar","/app.jar"]
