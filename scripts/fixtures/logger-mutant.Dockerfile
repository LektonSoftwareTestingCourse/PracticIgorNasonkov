FROM maven:3.9.16-eclipse-temurin-21-alpine AS build
WORKDIR /app
COPY services/pom.xml pom.xml
COPY services/common common
COPY services/transaction-logger transaction-logger
# Mutation is applied only to the disposable build layer. Repository files stay intact.
# Both the lookup and the persisted UUID must change: otherwise the PK would still deduplicate.
RUN sed -i 's/transactionRepository.findById(request.id())/transactionRepository.findById(java.util.UUID.randomUUID())/g' transaction-logger/src/main/java/com/processing/transactionlogger/service/TransactionService.java
RUN sed -i 's/savedTransaction = transactionRepository.saveAndFlush(transactionMapper.toEntity(request));/var mutant = transactionMapper.toEntity(request); mutant.setId(java.util.UUID.randomUUID()); savedTransaction = transactionRepository.saveAndFlush(mutant);/' transaction-logger/src/main/java/com/processing/transactionlogger/service/TransactionService.java
RUN --mount=type=cache,target=/root/.m2,sharing=locked mvn -Ptransaction-logger -pl transaction-logger -am package -DskipTests
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /app/transaction-logger/target/transaction-logger-*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
