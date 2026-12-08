FROM postgres:15-alpine

RUN apk add --no-cache postgresql-contrib

# Как и локальный стенд, CI должен получать все SQL-миграции.
# PostgreSQL выполняет их по имени при первом запуске на пустом томе.
COPY init/*.sql /docker-entrypoint-initdb.d/

EXPOSE 5432
