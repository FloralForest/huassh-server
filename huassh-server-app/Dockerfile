# 基础镜像，可以先执行 docker pull openjdk:17-jdk-slim
FROM openjdk:17-jdk-slim

# 作者
MAINTAINER xiaofuge

# 配置
ENV PARAMS=""

# 容器沿用原有端口和监听方式，覆盖本地 dev 的回环地址。
ENV SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8091

# 时区
ENV TZ=PRC
RUN ln -snf /usr/share/zoneinfo/$TZ /etc/localtime && echo $TZ > /etc/timezone

# 添加应用
ADD target/huassh-server-app.jar /huassh-server-app.jar

ENTRYPOINT ["sh","-c","java -jar $JAVA_OPTS /huassh-server-app.jar $PARAMS"]
