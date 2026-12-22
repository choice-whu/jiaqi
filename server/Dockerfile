FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mkdir -p /opt/bge && cd /opt/bge && \
    base=https://huggingface.co/Xenova/bge-small-zh-v1.5/resolve/75c43b069aac4d136ba6bc1122f995fedcfd2781 && \
    curl -fsSL --retry 3 --max-time 120 "$base/onnx/model_quantized.onnx" -o model_quantized.onnx && \
    curl -fsSL --retry 3 --max-time 60 "$base/tokenizer.json" -o tokenizer.json && \
    echo "15b717c382bcb518ba457b93ea6850ede7f4f1cd8937454aa06972366cd19bcc  model_quantized.onnx" | sha256sum -c - && \
    echo "48cea5d44424912a6fd1ea647bf4fe50b55ab8b1e5879c3275f80e339e8fae26  tokenizer.json" | sha256sum -c -
COPY src src
RUN mvn -B -ntp verify
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /opt/bge /opt/bge
COPY --from=build --chown=10001:10001 /src/target/jiaqi-1.0.0.jar app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-jar","app.jar"]
