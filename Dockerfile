# Java 21 런타임(JRE) 기반 이미지 사용
FROM eclipse-temurin:21-jre

# 컨테이너 내부 작업 디렉토리 설정
WORKDIR /app

# 서버의 기준 시간대. DB에 시간대 없이 저장하는 시각이 이 값을 따르므로, 바꾸면 이미 저장된 시각과 어긋난다
ENV TZ=Asia/Seoul

# 빌드된 JAR 파일을 컨테이너로 복사
COPY build/libs/*.jar app.jar

# 컨테이너 실행 시 Java 애플리케이션 실행
ENTRYPOINT ["java","-jar","app.jar"]