# 部署镜像：z-rpc-admin 不在根 reactor 内，先安装依赖模块再单独打包：
#   mvn -B install -DskipTests
#   mvn -B -f z-rpc-admin/pom.xml package -DskipTests
# 再 docker build --platform linux/amd64 -t <image>:<yyyymmdd>-<main sha> .
FROM --platform=linux/amd64 docker.m.daocloud.io/library/eclipse-temurin:17-jre-jammy
LABEL maintainer="zifang"
ENV TZ=Asia/Shanghai
WORKDIR /app
COPY z-rpc-admin/target/z-rpc-admin-*.jar /app/app.jar
EXPOSE 19090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
